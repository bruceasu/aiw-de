package me.asu.aidev.worker.application;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import me.asu.aidev.authority.AuthorityRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** The manager can detect recurrence offline. Only a person can request a model comparison. */
@Service
public class ManagerPatrol {
    private static final Logger LOG = LoggerFactory.getLogger(ManagerPatrol.class);
    private final AuthorityRepository db;

    public ManagerPatrol(AuthorityRepository db) { this.db = db; }

    public record Problem(String definition, String node, String kind, String code) {}
    public record Source(String attemptId, String taskId, String runId, int reviewRevision,
                         String evidenceDigest, String expected, long observedMs) {}
    public record Issue(Problem problem, List<Source> sources) {}
    record Observation(Problem problem, Source source) {}

    // The same employee can work on several unrelated workflows. Never group across definitions or nodes.
    List<Observation> recent(String actor, String member) {
        return db.jdbc().query("""
                SELECT t.definition_id,CASE WHEN t.definition_id IS NULL THEN
                       (SELECT instruction FROM work_task WHERE id=t.task_id) END AS standalone,
                       t.node_key,t.task_id,t.run_id,e.id,e.state,e.completion_verdict,
                       e.failure_category,e.termination_reason,r.revision,r.evidence_digest,r.human_verdict,
                       CASE WHEN e.state='FAILED' THEN e.finished_at_epoch_ms ELSE r.created_ms END AS observed_ms
                """ + MemberReviews.SCOPE + """
                  AND t.run_id IS NOT NULL AND (r.revision IS NOT NULL OR e.state='FAILED')
                ORDER BY observed_ms DESC,e.id DESC LIMIT 100
                """, (rs, n) -> {
            boolean failed = "FAILED".equals(rs.getString("state"));
            String verdict = rs.getString("completion_verdict");
            String human = rs.getString("human_verdict");
            String kind = failed ? "EXECUTION_FAILURE" : Objects.equals(verdict, human) ? "AGREEMENT"
                    : "PASS".equals(verdict) ? "FALSE_PASS" : "FALSE_REPAIR";
            String code = failed ? Objects.toString(rs.getString("termination_reason"), "") : "";
            if (failed && code.isBlank()) code = Objects.toString(rs.getString("failure_category"), "");
            String definition=rs.getString("definition_id");
            if(definition==null) {
                String instruction=rs.getString("standalone");
                definition=instruction==null || instruction.isBlank() ? "run:"+rs.getString("run_id")
                        : "task:"+AuthorityRepository.hash(instruction);
            }
            var problem = new Problem(definition,rs.getString("node_key"),kind,code);
            return new Observation(problem,new Source(rs.getString("id"),rs.getString("task_id"),
                    rs.getString("run_id"),failed?0:rs.getInt("revision"),failed?null:rs.getString("evidence_digest"),
                    failed?null:human,rs.getLong("observed_ms")));
        },actor,member);
    }

    @Scheduled(initialDelayString="${aiwde.manager.patrol-initial-ms:60000}",
               fixedDelayString="${aiwde.manager.patrol-interval-ms:900000}")
    public void tick() {
        // A stopped service or a lost response must not silently spend a second pair of calls.
        db.jdbc().update("""
                UPDATE worker_team_improvement SET state='FAILED',revision=revision+1,updated_ms=?
                WHERE state='EVALUATING' AND updated_ms<?
                """,System.currentTimeMillis(),System.currentTimeMillis()-360_000L);
        scanMembers(null);
    }

    public int scan(String actor) {
        return scanMembers(Objects.requireNonNull(actor));
    }

    private int scanMembers(String actor) {
        String sql = """
                SELECT m.id,m.actor FROM worker_team_member m WHERE m.state<>'ARCHIVED'
                AND EXISTS(SELECT 1 FROM worker_team_assignment a WHERE a.member_id=m.id)
                """;
        var employees = actor == null ? db.jdbc().queryForList(sql)
                : db.jdbc().queryForList(sql+" AND m.actor=?",actor);
        int created=0;
        for (var employee : employees) {
            try {
                created+=inspect((String)employee.get("actor"),(String)employee.get("id"));
            } catch (RuntimeException error) {
                if (actor!=null) throw error;
                LOG.warn("Manager patrol skipped a member after a {}. No work was dispatched.",error.getClass().getSimpleName());
            }
        }
        return created;
    }

    private int inspect(String actor,String member) {
        List<Observation> recent=recent(actor,member);
        var closed=new HashMap<String,Long>();
        db.jdbc().query("""
                SELECT group_key,MAX(updated_ms) FROM worker_team_improvement
                WHERE actor=? AND member_id=? AND state IN ('APPROVED','DISMISSED') GROUP BY group_key
                """,row->{closed.put(row.getString(1),row.getLong(2));},actor,member);
        var groups=new LinkedHashMap<Problem,Map<String,Source>>();
        for (Observation obs : recent) {
            Problem problem=obs.problem();
            if (problem.kind().equals("AGREEMENT") || problem.kind().equals("EXECUTION_FAILURE") && problem.code().isBlank()) continue;
            // A task with ten retries is one case, even when all ten attempts failed.
            groups.computeIfAbsent(problem,key->new LinkedHashMap<>()).putIfAbsent(obs.source().taskId(),obs.source());
        }
        long now=System.currentTimeMillis();
        var active=db.jdbc().queryForList("""
                SELECT id,revision,issue_json FROM worker_team_improvement
                WHERE member_id=? AND actor=? AND state IN ('OPEN','DRAFT','FAILED','EVALUATED')
                """,member,actor);
        for(var row:active) {
            var issue=db.decode((String)row.get("issue_json"),Issue.class);
            var current=groups.get(issue.problem());
            if (current==null || !current.values().containsAll(issue.sources()))
                db.jdbc().update("""
                        UPDATE worker_team_improvement SET state='STALE',revision=revision+1,updated_ms=?
                        WHERE id=? AND revision=?
                        """,now,row.get("id"),row.get("revision"));
        }
        int created=0;
        for (var entry:groups.entrySet()) {
            String group=AuthorityRepository.hash(db.encode(List.of(actor,member,entry.getKey())));
            long since=closed.getOrDefault(group,0L);
            var sources=entry.getValue().values().stream().filter(s->s.observedMs()>since).limit(4).toList();
            if (sources.size()<2) continue;
            String issue=db.encode(new Issue(entry.getKey(),sources));
            String id=AuthorityRepository.hash(group+"\n"+issue);
            created+=db.jdbc().update("""
                    INSERT INTO worker_team_improvement(id,actor,member_id,group_key,issue_json,state,revision,created_ms,updated_ms)
                    SELECT ?,?,?,?,?, 'OPEN',1,?,? FROM worker_team_member WHERE id=? AND actor=? AND state<>'ARCHIVED'
                    ON CONFLICT DO NOTHING
                    """,id,actor,member,group,issue,now,now,member,actor);
        }
        return created;
    }
}
