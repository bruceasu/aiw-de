package me.asu.aidev.execution.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.run.NativeRunLifecycle;
import me.asu.aidev.execution.tools.SharedToolAccess;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.execution.application.ExecutionLocations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Settles local model deadlines with exact stop evidence and no workspace or external tool effects. */
@Service
public class ManagerTaskRecovery {
    private static final String ACTOR = "manager:recovery";
    private static final String EVIDENCE_OWNER = "aiw.worker.attempt.v1";
    private final AuthorityRepository db;
    private final AuthorityBoundary authority;
    private final WorkTaskRepository tasks;
    private final ExecutionYieldService yields;
    private final NativeRunLifecycle runs;
    private final WebConsoleSecurityService security;
    private final ExecutionLocations locations;

    public ManagerTaskRecovery(AuthorityRepository db, AuthorityBoundary authority, WorkTaskRepository tasks,
                               ExecutionYieldService yields, NativeRunLifecycle runs,
                               WebConsoleSecurityService security, ExecutionLocations locations) {
        this.db = db;
        this.authority = authority;
        this.tasks = tasks;
        this.yields = yields;
        this.runs = runs;
        this.security = security;
        this.locations = locations;
    }

    private record Candidate(String task, String attempt, String worker, String lease, String operation,
                             String plan, String evidenceRef) {}

    @Transactional
    public void closeConfirmedLocalDeadlines(int limit) {
        if (!security.localOnly()) return;
        authority.lock();
        long now = System.currentTimeMillis();
        var candidates = db.jdbc().query("""
                SELECT t.id,a.id,a.worker_id,a.lease_token,o.operation_id,x.plan_id,
                       (SELECT done.evidence_ref FROM execution_operation done
                         WHERE done.attempt_id=a.id AND done.state='SUCCEEDED' AND done.evidence_ref IS NOT NULL
                         ORDER BY done.finished_ms DESC LIMIT 1) AS evidence_ref
                  FROM work_task t JOIN execution_attempt a ON a.task_id=t.id AND a.lease_token=t.lease_token
                  JOIN worker w ON w.id=a.worker_id
                  JOIN execution_context x ON x.task_id=t.id
                  JOIN execution_operation o ON o.task_id=t.id AND o.attempt_id=a.id AND o.tool_id='MODEL' AND o.state='UNKNOWN'
                 WHERE t.subject_type IN ('user-task','goal-task') AND t.skill_ref='workspace-work'
                   AND t.state='RUNNING' AND a.state='RUNNING' AND t.lease_expires_at_epoch_ms<=?
                   AND a.worker_id=t.current_worker_id AND w.runtime_type LIKE 'codex-app-server:%'
                   AND NOT EXISTS (SELECT 1 FROM execution_operation other WHERE other.task_id=t.id AND (
                      (other.state IN ('STARTED','UNKNOWN') AND other.operation_id<>o.operation_id)
                      OR (other.attempt_id=a.id AND other.tool_id NOT IN ('READ','SEARCH','MODEL'))))
                ORDER BY t.lease_expires_at_epoch_ms DESC LIMIT ?
                """, (row, index) -> new Candidate(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4), row.getString(5), row.getString(6), row.getString(7)), now, limit);
        for (var candidate : candidates) {
            var task = tasks.find(new TaskId(candidate.task())).orElseThrow();
            if (task.requiredCapabilities().contains(SharedToolAccess.CAPABILITY)) continue;
            var evidence = confirmedStop(locations.localWorkerEvidenceRoot(), candidate.evidenceRef(),
                    candidate.task(), candidate.attempt(), candidate.operation());
            if (evidence == null) continue;

            var decision = new GuardContract.Reconcile(candidate.operation(), "FAILED", evidence.evidenceRef(), evidence.evidenceDigest());
            int settled = db.jdbc().update("""
                    UPDATE execution_operation SET state='RECONCILED',reconciliation_json=?,finished_ms=?
                     WHERE operation_id=? AND state='UNKNOWN'
                    """, db.encode(decision), now, candidate.operation());
            if (settled != 1) continue;
            // Stop releases execution capacity. The provider's unknown usage retains its budget exposure.
            db.jdbc().update("UPDATE execution_meter SET usage_unknown=TRUE,time_unknown=TRUE WHERE attempt_id=? AND settled=FALSE",candidate.attempt());
            yields.stopped(candidate.task(), new GuardContract.Lease(candidate.worker(), candidate.attempt(), candidate.lease()));
            runs.settled(candidate.attempt());
            db.jdbc().update("UPDATE execution_attempt SET failure_category='MODEL_ERROR',termination_reason='ATTEMPT_DEADLINE_EXCEEDED' WHERE id=?",
                    candidate.attempt());
            db.jdbc().update("INSERT INTO execution_stop_evidence VALUES(?,?)",candidate.attempt(),db.encode(evidence));
            db.audit("PLAN:" + candidate.plan(), null, candidate.attempt(), ACTOR, "GUARDED_PROCESS_STOP_CONFIRMED", db.encode(evidence));
            tasks.recordControlEvent(AuthorityRepository.hash(ACTOR + candidate.attempt()), task.id(), candidate.attempt(),
                    "MANAGER_CONFIRMED_DEADLINE_STOP", ACTOR, "经理确认模型进程已停止，关闭超时执行。用量继续按未知结算。",
                    false, Instant.ofEpochMilli(now));
        }
    }

    GuardContract.StopEvidence confirmedStop(Path root, String ref, String task, String attempt, String operation) {
        if (ref == null || !ref.matches("[0-9a-f]{32}/events\\.jsonl")) return null;
        Path events = root.resolve(ref);
        Path owner = events.resolveSibling("owner.json");
        try {
            if (!root.toRealPath().equals(root) || !events.toRealPath().equals(events)
                    || !owner.toRealPath().equals(owner) || !Files.isRegularFile(events) || !Files.isRegularFile(owner)
                    || Files.size(owner) > 4096 || Files.size(events) > 4 * 1024 * 1024) return null;
            Map<?,?> identity = db.decodeComplete(Files.readString(owner), Map.class);
            if (!EVIDENCE_OWNER.equals(identity.get("owner")) || !task.equals(identity.get("taskId"))
                    || !attempt.equals(identity.get("attemptId"))) return null;
            String content = Files.readString(events);
            var lines = content.lines().toList();
            if (lines.size() < 5 || !content.endsWith("\n")) return null;
            var end = lines.subList(lines.size() - 4, lines.size());
            if (!event(end.get(0), task, attempt, "resource-terminal", "status", "confirmed", "runtime", "codex-app-server")
                    || !event(end.get(1), task, attempt, "attempt-failed", "phase", "MODEL_ERROR", "code", "ATTEMPT_CANCELLED")
                    || !event(end.get(2), task, attempt, "attempt-cancelled", "reason", "deadline")
                    || !event(end.get(3), task, attempt, "resource-terminal", "status", "unknown", "code", "WORKSPACE_PRESERVED")) return null;
            // The final admitted operation must be this model call. No later tool may have started.
            for (int index = lines.size() - 5; index >= 0; index--) {
                String line = lines.get(index);
                Map<?,?> entry = db.decodeComplete(line, Map.class);
                if ("guard-start".equals(entry.get("event"))) {
                    if (!task.equals(entry.get("taskId")) || !attempt.equals(entry.get("attemptId"))
                            || !operation.equals(entry.get("operation")) || !"MODEL".equals(entry.get("tool"))) return null;
                    return new GuardContract.StopEvidence(attempt, ref, AuthorityRepository.hash(content), true);
                }
                if ("guard-finished".equals(entry.get("event")) || "model-terminal".equals(entry.get("event"))
                        || "guard-intent".equals(entry.get("event"))) return null;
            }
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            return null;
        }
        return null;
    }

    private boolean event(String line, String task, String attempt, String kind, String... fields) {
        Map<?,?> entry = db.decodeComplete(line, Map.class);
        if (!task.equals(entry.get("taskId")) || !attempt.equals(entry.get("attemptId")) || !kind.equals(entry.get("event"))) return false;
        for (int index = 0; index < fields.length; index += 2)
            if (!fields[index + 1].equals(entry.get(fields[index]))) return false;
        return true;
    }
}
