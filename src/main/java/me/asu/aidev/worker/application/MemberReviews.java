package me.asu.aidev.worker.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.workflow.jdbc.JdbcWorkflowTaskReadRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Retrospective labels on individual attempts. A label never transitions or replays a task. */
@Service
public class MemberReviews {
    private final AuthorityRepository db;
    private final AuthorityBoundary boundary;
    private final TeamMembers members;
    private final JdbcWorkflowTaskReadRepository reads;

    public MemberReviews(AuthorityRepository db, AuthorityBoundary boundary, TeamMembers members,
                         JdbcWorkflowTaskReadRepository reads) {
        this.db = db;
        this.boundary = boundary;
        this.members = members;
        this.reads = reads;
    }

    public record Decision(String attemptId, String evidenceDigest, Integer expectedRevision,
                           String humanVerdict, String rationale, String lesson) {}
    public record Review(int revision, String humanVerdict, String rationale, String lesson, long createdMs) {}
    public record Evidence(String attemptId, int attemptNo, String taskId, String runId, String node,
                           long memberRevision, int instructionRevision, String model, String profileVersion,
                           long finishedMs, String reported, String summary, String failureCategory,
                           String failureCode, String resultRevision) {}
    public record Case(Evidence evidence, String evidenceDigest, Review review, String changedSkill, Integer skillVersion) {}
    public record Counts(long agreements, long falsePasses, long falseRepairs, long failed, long pending) {}
    public record Page(List<Case> cases, boolean more, Counts counts) {}
    public record Change(String attemptId, String runId, String commandStatus, String humanVerdict) {}
    public record Trial(String commandId, Counts baseline, Counts proposed, int missingReceipts, List<Change> changes) {}

    private static final int PAGE_SIZE = 12;
    private static final int TRIAL_SIZE = 30;
    // Read attempts directly. A later retry may have changed both the current task and the workflow event.
    static final String SCOPE = """
            FROM worker_team_member m
            JOIN (
                SELECT a.member_id,t.task_id,t.run_id,t.node_key,a.profile_json,w.actor,w.definition_id
                  FROM worker_team_assignment a JOIN workflow_execution w ON w.id=a.run_id
                  JOIN worker_team_task t ON t.run_id=a.run_id AND t.node_key=a.node_key
                UNION ALL
                SELECT a.member_id,a.task_id,NULL,NULL,a.profile_json,NULL,NULL
                  FROM task_member_assignment a
            ) t ON t.member_id=m.id AND (t.run_id IS NULL OR t.actor=m.actor)
            JOIN execution_attempt e ON e.task_id=t.task_id
            LEFT JOIN worker_team_review r ON r.attempt_id=e.id AND r.member_id=m.id AND r.actor=m.actor
              AND r.revision=(SELECT MAX(v.revision) FROM worker_team_review v WHERE v.attempt_id=e.id)
            WHERE m.actor=? AND m.id=? AND e.finished_at_epoch_ms IS NOT NULL
              AND (e.state='FAILED' OR (e.state='COMPLETED' AND e.completion_verdict IN ('PASS','REPAIR_REQUIRED')
                   AND NULLIF(TRIM(e.completion_summary),'') IS NOT NULL))
            """;
    private static final String CASES = """
            SELECT e.id, e.attempt_no, t.task_id, t.run_id, t.node_key, t.profile_json, e.instruction_revision,
                   e.ai_model, e.ai_profile_version, e.finished_at_epoch_ms, e.state, e.completion_verdict,
                   e.completion_summary, e.failure_category, e.termination_reason, e.result_revision,
                   r.revision, r.human_verdict, r.rationale, r.lesson, r.created_ms,
                   (SELECT s.skill_ref FROM worker_team_skill_revision s WHERE s.member_id=m.id
                      AND s.source_task_id=t.task_id AND e.completion_verdict='PASS' ORDER BY s.skill_ref LIMIT 1) AS changed_skill,
                   (SELECT s.version FROM worker_team_skill_revision s WHERE s.member_id=m.id
                      AND s.source_task_id=t.task_id AND e.completion_verdict='PASS' ORDER BY s.skill_ref LIMIT 1) AS skill_version
            """ + SCOPE;

    private static Review review(ResultSet row) throws SQLException {
        return new Review(row.getInt("revision"), row.getString("human_verdict"), row.getString("rationale"),
                row.getString("lesson"), row.getLong("created_ms"));
    }

    private Case readCase(ResultSet row, int index) throws SQLException {
        var frozen = db.decode(row.getString("profile_json"), TeamMembers.Profile.class);
        var evidence = new Evidence(row.getString("id"), row.getInt("attempt_no"), row.getString("task_id"),
                row.getString("run_id"), row.getString("node_key"), frozen.revision(), row.getInt("instruction_revision"),
                row.getString("ai_model"), row.getString("ai_profile_version"), row.getLong("finished_at_epoch_ms"),
                "FAILED".equals(row.getString("state")) ? "FAILED" : row.getString("completion_verdict"),
                row.getString("completion_summary"), row.getString("failure_category"),
                row.getString("termination_reason"), row.getString("result_revision"));
        return new Case(evidence, AuthorityRepository.hash(db.encode(evidence)),
                row.getObject("revision") == null ? null : review(row), row.getString("changed_skill"),
                row.getObject("skill_version") == null ? null : row.getInt("skill_version"));
    }

    Case find(String actor, String member, String attempt) {
        if (attempt == null || attempt.isBlank() || attempt.length() > 128)
            throw new IllegalArgumentException("Select a finished attempt");
        return db.jdbc().query(CASES + " AND e.id=?", this::readCase, actor, member, attempt)
                .stream().findFirst().orElseThrow(NoSuchElementException::new);
    }

    static class Tally {
        long agreements, falsePasses, falseRepairs, failed, pending;

        void add(String reported, String human, long count) {
            if (human == null) pending += count;
            else if ("FAILED".equals(human)) failed += count;
            else if (human.equals(reported)) agreements += count;
            else if ("PASS".equals(reported)) falsePasses += count;
            else falseRepairs += count;
        }

        Counts counts() { return new Counts(agreements, falsePasses, falseRepairs, failed, pending); }
    }

    @Transactional(readOnly = true)
    public Page page(String actor, String member, String view, int page) {
        members.get(actor, member);
        if (page < 0 || page > 1_000_000) throw new IllegalArgumentException("Invalid review page");
        String filter = switch (view) {
            case "ALL" -> "";
            case "PENDING" -> " AND r.revision IS NULL";
            case "REVIEWED" -> " AND r.revision IS NOT NULL";
            case "DISAGREEMENTS" -> " AND e.state='COMPLETED' AND e.completion_verdict<>r.human_verdict";
            case "FAILED" -> " AND e.state='FAILED'";
            default -> throw new IllegalArgumentException("Invalid review view");
        };
        var rows = db.jdbc().query(CASES + filter + " ORDER BY e.finished_at_epoch_ms DESC,e.id DESC LIMIT ? OFFSET ?",
                this::readCase, actor, member, PAGE_SIZE + 1, PAGE_SIZE * page);
        var counts = new Tally();
        db.jdbc().query("SELECT e.completion_verdict,r.human_verdict,COUNT(*) AS n " + SCOPE
                        + " GROUP BY e.completion_verdict,r.human_verdict",
                row -> { counts.add(row.getString(1), row.getString(2), row.getLong(3)); }, actor, member);
        return new Page(rows.stream().limit(PAGE_SIZE).toList(), rows.size() > PAGE_SIZE, counts.counts());
    }

    @Transactional(readOnly = true)
    public List<Review> history(String actor, String member, String attempt) {
        members.get(actor, member);
        find(actor, member, attempt);
        return db.jdbc().query("""
                SELECT revision,human_verdict,rationale,lesson,created_ms FROM worker_team_review
                WHERE attempt_id=? AND member_id=? AND actor=? ORDER BY revision DESC LIMIT 20
                """, (row, index) -> review(row), attempt, member, actor);
    }

    private static String text(String raw, int max, boolean required) {
        String value = Objects.toString(raw, "").strip();
        if ((required && value.isEmpty()) || value.length() > max || value.indexOf(0) >= 0)
            throw new IllegalArgumentException("Check the review reason and lesson length");
        return value;
    }

    @Transactional
    public Review decide(String actor, String member, Decision input) {
        if (input == null || input.expectedRevision() == null || input.expectedRevision() < 0)
            throw new IllegalArgumentException("Review revision required");
        boundary.lock();
        if (members.get(actor, member).state().equals("ARCHIVED"))
            throw new IllegalStateException("Archived members are read-only");
        Case current = find(actor, member, input.attemptId());
        if (!current.evidenceDigest().equals(input.evidenceDigest()))
            throw new IllegalStateException("Attempt evidence changed. Reload the review.");
        String human = input.humanVerdict();
        boolean failure = "FAILED".equals(current.evidence().reported());
        if (failure ? !"FAILED".equals(human) : !("PASS".equals(human) || "REPAIR_REQUIRED".equals(human)))
            throw new IllegalArgumentException("Choose a verdict for this type of attempt");
        String reason = text(input.rationale(), 1000, true);
        String lesson = text(input.lesson(), 2000, false);
        Review previous = current.review();
        int revision = previous == null ? 0 : previous.revision();
        if (previous != null && (input.expectedRevision() == revision || input.expectedRevision() == revision - 1)
                && previous.humanVerdict().equals(human) && previous.rationale().equals(reason) && previous.lesson().equals(lesson))
            return previous;
        if (input.expectedRevision() != revision)
            throw new IllegalStateException("Review changed. Reload before deciding.");
        long now = System.currentTimeMillis();
        db.jdbc().update("""
                INSERT INTO worker_team_review(attempt_id,revision,member_id,actor,evidence_digest,human_verdict,rationale,lesson,created_ms)
                VALUES(?,?,?,?,?,?,?,?,?)
                """, input.attemptId(), revision + 1, member, actor, current.evidenceDigest(), human, reason, lesson, now);
        return new Review(revision + 1, human, reason, lesson, now);
    }

    /** Simulate one additional required check on the same labelled reports, without running any command. */
    @Transactional(readOnly = true)
    public Trial trial(String actor, String member, String commandId) {
        members.get(actor, member);
        if (commandId == null || commandId.isBlank() || commandId.length() > 80 || commandId.indexOf(0) >= 0)
            throw new IllegalArgumentException("Enter a command ID");
        var cases = db.jdbc().queryForList("""
                SELECT e.id,t.task_id,t.run_id,e.completion_verdict,r.human_verdict
                """ + SCOPE + """
                  AND t.run_id IS NOT NULL AND e.state='COMPLETED' AND r.human_verdict IN ('PASS','REPAIR_REQUIRED')
                ORDER BY r.created_ms DESC,e.id DESC LIMIT ?
                """, actor, member, TRIAL_SIZE);
        var baseline = new Tally();
        var proposed = new Tally();
        var changes = new ArrayList<Change>();
        int missing = 0;
        for (var row : cases) {
            String id = (String) row.get("id");
            String report = (String) row.get("completion_verdict");
            String human = (String) row.get("human_verdict");
            baseline.add(report, human, 1);
            if (report.equals("PASS")) {
                var receipt = reads.requiredChecks((String) row.get("task_id"), id, List.of(commandId)).getFirst();
                if (receipt.status().equals("Not recorded")) missing++;
                if (!receipt.status().equals("Check passed")) {
                    changes.add(new Change(id, (String) row.get("run_id"), receipt.status(), human));
                    report = "REPAIR_REQUIRED";
                }
            }
            proposed.add(report, human, 1);
        }
        return new Trial(commandId, baseline.counts(), proposed.counts(), missing, List.copyOf(changes));
    }
}
