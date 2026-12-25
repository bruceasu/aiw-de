package me.asu.aidev.work.jdbc;

import me.asu.aidev.execution.domain.ExpiredLease;
import me.asu.aidev.execution.domain.LeaseToken;
import me.asu.aidev.execution.domain.TaskLease;
import me.asu.aidev.work.domain.CapabilitySetCodec;
import me.asu.aidev.work.domain.ReadyTaskCandidate;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskInstructionRevision;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.worker.domain.WorkerId;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcWorkTaskRepository implements WorkTaskRepository {
    private static final String VISIBLE = "t.subject_type='user-task' AND t.subject_id=?";
    // Losing a lease cannot establish whether an external action happened.
    private static final String RUNNING_EVENT = "state='RUNNING' AND task_type='EXTERNAL_WORK' AND subject_type='user-task'";
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final WorkDatabaseDialect dialect;

    public JdbcWorkTaskRepository(JdbcTemplate jdbc, DataSource dataSource, WorkDatabaseDialect dialect) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.dialect = dialect;
    }

    @Override
    @Transactional
    public void insert(WorkTask task) {
        jdbc.update("""
                INSERT INTO work_task(
                    id,task_type,state,subject_type,subject_id,required_capabilities,skill_ref,instruction,
                    repository_ref,base_revision,priority,version,attempt_no,created_at_epoch_ms,updated_at_epoch_ms
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                task.id().value(), task.type().name(), task.state().name(), task.subjectType(), task.subjectId(),
                CapabilitySetCodec.encode(task.requiredCapabilities()), task.skillRef(), task.instruction(),
                task.repositoryRef(), task.baseRevision(), task.priority().value(), task.version(),
                0, task.createdAt().toEpochMilli(), task.updatedAt().toEpochMilli());
        insertInitialRevision(task);
    }

    @Override
    @Transactional
    public boolean insertIfAbsent(WorkTask task) {
        boolean inserted = jdbc.update("""
                INSERT INTO work_task(
                    id,task_type,state,subject_type,subject_id,required_capabilities,skill_ref,instruction,
                    repository_ref,base_revision,priority,version,attempt_no,created_at_epoch_ms,updated_at_epoch_ms
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(id) DO NOTHING
                """,
                task.id().value(), task.type().name(), task.state().name(), task.subjectType(), task.subjectId(),
                CapabilitySetCodec.encode(task.requiredCapabilities()), task.skillRef(), task.instruction(),
                task.repositoryRef(), task.baseRevision(), task.priority().value(), task.version(),
                0, task.createdAt().toEpochMilli(), task.updatedAt().toEpochMilli()) == 1;
        if (inserted) insertInitialRevision(task);
        return inserted;
    }

    @Override
    public Optional<WorkTask> find(TaskId id) {
        return jdbc.query("""
                SELECT id,task_type,state,subject_type,subject_id,required_capabilities,skill_ref,instruction,
                       repository_ref,base_revision,priority,version,instruction_revision,created_at_epoch_ms,updated_at_epoch_ms
                  FROM work_task WHERE id=?
                """, rs -> rs.next() ? Optional.of(mapTask(rs)) : Optional.empty(), id.value());
    }

    @Override
    public List<WorkTask> findVisible(String actor,String execution) {
        String order=" ORDER BY t.updated_at_epoch_ms DESC,t.id";
        if(execution==null)
            return jdbc.query("SELECT t.* FROM work_task t WHERE "+VISIBLE+order,
                    (row,index)->mapTask(row),actor);
        return jdbc.query("SELECT t.* FROM work_task t WHERE EXISTS (SELECT 1 FROM execution_context x WHERE x.task_id=t.id AND x.plan_id=?) AND "+VISIBLE+order,
                (row,index)->mapTask(row),execution,actor);
    }

    private static final String REWORK = """
            t.state='COMPLETED' AND NOT EXISTS (
                SELECT 1 FROM work_task_correction c WHERE c.completed_task_id=t.id)
            AND EXISTS (
                SELECT 1 FROM execution_attempt a
                 WHERE a.task_id=t.id AND a.attempt_no=t.attempt_no AND a.state='COMPLETED'
                   AND NOT EXISTS (SELECT 1 FROM work_task_control_event r WHERE r.id='rework-'||a.id)
                   AND (SELECT e.action FROM work_task_control_event e
                         WHERE e.task_id=t.id AND e.attempt_id=a.id AND e.action IN
                           ('MANAGER_ACCEPTED','MANAGER_CHANGES_REQUIRED','MANAGER_INSUFFICIENT_EVIDENCE',
                            'REVIEWER_ACCEPTED','REVIEWER_CHANGES_REQUIRED','REVIEWER_INSUFFICIENT_EVIDENCE')
                         ORDER BY e.created_at_epoch_ms DESC, e.id DESC LIMIT 1)
                       IN ('MANAGER_CHANGES_REQUIRED','MANAGER_INSUFFICIENT_EVIDENCE',
                           'REVIEWER_CHANGES_REQUIRED','REVIEWER_INSUFFICIENT_EVIDENCE'))
            """;

    @Override
    public List<String> findReworkIds(List<String> completedIds) {
        String placeholders = String.join(",", java.util.Collections.nCopies(completedIds.size(), "?"));
        return jdbc.queryForList("SELECT t.id FROM work_task t WHERE t.id IN (" + placeholders + ") AND " + REWORK,
                String.class, completedIds.toArray());
    }

    // Match the task detail's phase precedence before counting or limiting rows.
    private static final String ACTIVE_STATE = """
            CASE WHEN t.state IN ('CLAIMED','RUNNING','YIELDING')
                       AND a.id IS NOT NULL AND t.lease_expires_at_epoch_ms<=? THEN 'INTERRUPTED'
                 WHEN t.state IN ('READY','BLOCKED') OR
                      (t.state='RUNNING' AND a.stop_requested_at_epoch_ms IS NULL
                       AND EXISTS (SELECT 1 FROM work_task_control_event s WHERE s.id='pausable-'||a.id))
                 THEN COALESCE((
                       SELECT CASE WHEN p.attempt_id IS NULL OR ack.id IS NOT NULL THEN 'PAUSED' ELSE 'PAUSING' END
                         FROM work_task_control_event p
                         LEFT JOIN work_task_control_event ack ON ack.id='ack-'||p.id
                        WHERE p.task_id=t.id AND p.action='TASK_PAUSE_REQUESTED'
                          AND COALESCE(p.attempt_id,'')=COALESCE(a.id,'')
                          AND NOT EXISTS (SELECT 1 FROM work_task_control_event r WHERE r.id='continue-'||p.id)
                        LIMIT 1),t.state)
                 ELSE t.state END
            """;

    @Override
    public Page findVisiblePage(String actor, String execution, String state, String query, int page, int pageSize, long now) {
        var args = new ArrayList<Object>();
        String from = " FROM work_task t";
        String where = " WHERE " + VISIBLE;
        args.add(actor);
        if (execution != null) {
            where += " AND EXISTS (SELECT 1 FROM execution_context x WHERE x.task_id=t.id AND x.plan_id=?)";
            args.add(execution);
        }
        if (!query.isEmpty()) {
            String pattern = "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where += " AND (LOWER(t.id) LIKE LOWER(?) ESCAPE '!' OR LOWER(t.instruction) LIKE LOWER(?) ESCAPE '!')";
            args.add(pattern);
            args.add(pattern);
        }
        switch (state) {
            case "" -> {}
            case "REWORK" -> where += " AND " + REWORK;
            case "READY", "BLOCKED", "CLAIMED", "RUNNING", "YIELDING", "PAUSED", "PAUSING", "INTERRUPTED" -> {
                from += " LEFT JOIN execution_attempt a ON a.task_id=t.id AND a.lease_token=t.lease_token";
                where += " AND t.state IN ('READY','BLOCKED','CLAIMED','RUNNING','YIELDING') AND " + ACTIVE_STATE + "=?";
                args.add(now);
                args.add(state);
            }
            default -> {
                where += " AND t.state=?";
                args.add(TaskState.valueOf(state).name());
            }
        }
        int total = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Integer.class, args.toArray());
        int totalPages = total == 0 ? 1 : 1 + (total - 1) / pageSize;
        int current = Math.min(page, totalPages);
        args.add(pageSize);
        args.add((current - 1) * pageSize);
        var rows = jdbc.query("SELECT t.*" + from + where + " ORDER BY t.updated_at_epoch_ms DESC,t.id LIMIT ? OFFSET ?",
                (rs, index) -> mapTask(rs), args.toArray());
        return new Page(rows, current, pageSize, total, totalPages);
    }

    @Override
    public boolean visible(TaskId id,String actor) {
        return !jdbc.queryForList("SELECT t.id FROM work_task t WHERE t.id=? AND "+VISIBLE,
                String.class,id.value(),actor).isEmpty();
    }

    @Override
    public List<TaskInstructionRevision> instructionRevisions(TaskId id) {
        return jdbc.query("""
                SELECT revision, instruction, actor, reason, predecessor_revision, created_at_epoch_ms
                  FROM work_task_instruction_revision
                 WHERE task_id=? ORDER BY revision
                """, (rs, rowNum) -> new TaskInstructionRevision(id, rs.getInt("revision"),
                rs.getString("instruction"), rs.getString("actor"), rs.getString("reason"),
                nullableInteger(rs, "predecessor_revision"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_ms"))), id.value());
    }

    @Override
    @Transactional
    public boolean reviseInstruction(TaskId id, TaskState expectedState, long expectedTaskVersion,
                                     int expectedInstructionRevision, String instruction,
                                     String actor, String reason, Instant updatedAt) {
        String normalizedInstruction = instruction == null ? "" : instruction.strip();
        if (actor == null || actor.isBlank()) throw new IllegalArgumentException("actor is blank");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason is blank");
        int changed = jdbc.update("""
                UPDATE work_task
                   SET instruction=?, instruction_revision=instruction_revision+1,
                       version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND version=? AND instruction_revision=? AND state=?
                """, normalizedInstruction, updatedAt.toEpochMilli(), id.value(),
                expectedTaskVersion, expectedInstructionRevision, expectedState.name());
        if (changed != 1) return false;
        jdbc.update("""
                INSERT INTO work_task_instruction_revision(
                    task_id, revision, instruction, actor, reason, predecessor_revision, created_at_epoch_ms
                ) VALUES(?,?,?,?,?,?,?)
                """, id.value(), expectedInstructionRevision + 1, normalizedInstruction,
                actor.strip(), reason.strip(), expectedInstructionRevision, updatedAt.toEpochMilli());
        return true;
    }

    @Override
    public boolean requeueRevoked(TaskId id, TaskState expectedState, WorkerId workerId,
                                  LeaseToken leaseToken, Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET state=CASE WHEN %s AND EXISTS (
                           SELECT 1 FROM execution_attempt a WHERE a.lease_token=work_task.lease_token
                           AND a.stop_acknowledged_at_epoch_ms IS NOT NULL
                       ) THEN 'FAILED' ELSE 'READY' END,
                       current_worker_id=NULL, lease_token=NULL,
                       lease_acquired_at_epoch_ms=NULL, lease_expires_at_epoch_ms=NULL,
                       lease_heartbeat_at_epoch_ms=NULL, version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state=? AND current_worker_id=? AND lease_token=?
                """.formatted(RUNNING_EVENT), updatedAt.toEpochMilli(), id.value(), expectedState.name(),
                workerId.value(), leaseToken.value()) == 1;
    }

    @Override
    public void recordControlEvent(String eventId, TaskId id, String attemptId, String action,
                                   String actor, String reason, boolean warningConfirmed, Instant createdAt) {
        jdbc.update("""
                INSERT INTO work_task_control_event(
                    id, task_id, attempt_id, action, actor, reason, warning_confirmed, created_at_epoch_ms
                ) VALUES(?,?,?,?,?,?,?,?)
                """, eventId, id.value(), attemptId, action, actor, reason,
                warningConfirmed ? 1 : 0, createdAt.toEpochMilli());
    }

    // Each pause has its own acknowledgement and resume IDs, even if two actions share a timestamp.
    @Override
    public Optional<Pause> pendingPause(TaskId id, String attemptId) {
        return jdbc.query("""
                SELECT p.id,ack.id AS acknowledged FROM work_task_control_event p
                  LEFT JOIN work_task_control_event ack ON ack.id='ack-'||p.id
                 WHERE p.task_id=? AND COALESCE(p.attempt_id,'')=? AND p.action='TASK_PAUSE_REQUESTED'
                   AND NOT EXISTS (SELECT 1 FROM work_task_control_event r WHERE r.id='continue-'||p.id)
                """, (row,i) -> new Pause(row.getString("id"),row.getString("acknowledged")!=null),
                id.value(),attemptId==null?"":attemptId).stream().findFirst();
    }

    @Override
    public boolean cancellationRequested(TaskId id, LeaseToken token) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM work_task_control_event c
                    JOIN execution_attempt e ON e.id=c.attempt_id AND e.task_id=c.task_id
                    WHERE c.task_id=? AND e.lease_token=? AND c.action='TASK_CANCEL_REQUESTED'
                )
                """, Boolean.class, id.value(), token.value()));
    }

    @Override
    public void linkCorrection(TaskId completedTaskId, TaskId correctionTaskId,
                               String actor, String reason, Instant createdAt) {
        jdbc.update("""
                INSERT INTO work_task_correction(
                    completed_task_id, correction_task_id, created_by, reason, created_at_epoch_ms
                ) VALUES(?,?,?,?,?)
                """, completedTaskId.value(), correctionTaskId.value(), actor, reason, createdAt.toEpochMilli());
    }

    @Override
    public List<WorkTask> findBySubjectAndType(String subjectType, String subjectId, TaskType type) {
        return jdbc.query("""
                SELECT id,task_type,state,subject_type,subject_id,required_capabilities,skill_ref,instruction,
                       repository_ref,base_revision,priority,version,instruction_revision,created_at_epoch_ms,updated_at_epoch_ms
                  FROM work_task
                 WHERE subject_type=? AND subject_id=? AND task_type=?
                 ORDER BY created_at_epoch_ms,id
                """, (rs, rowNum) -> mapTask(rs), subjectType, subjectId, type.name());
    }

    @Override
    public List<WorkTask> findBySubject(String subjectType, String subjectId) {
        return jdbc.query("""
                SELECT id,task_type,state,subject_type,subject_id,required_capabilities,skill_ref,instruction,
                       repository_ref,base_revision,priority,version,instruction_revision,created_at_epoch_ms,updated_at_epoch_ms
                  FROM work_task
                 WHERE subject_type=? AND subject_id=?
                 ORDER BY id
                """, (rs, rowNum) -> mapTask(rs), subjectType, subjectId);
    }

    @Override
    public List<WorkTask> findBySubjectAndState(String subjectType, String subjectId, TaskState state) {
        return jdbc.query("""
                SELECT id,task_type,state,subject_type,subject_id,required_capabilities,skill_ref,instruction,
                       repository_ref,base_revision,priority,version,instruction_revision,created_at_epoch_ms,updated_at_epoch_ms
                  FROM work_task
                 WHERE subject_type=? AND subject_id=? AND state=?
                 ORDER BY id
                """, (rs, rowNum) -> mapTask(rs), subjectType, subjectId, state.name());
    }

    @Override
    public boolean lock(TaskId id) {
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            return dialect.lockTask(connection, id);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot lock WorkTask " + id.value(), e);
        }
    }

    @Override
    public boolean transitionState(TaskId id, TaskState expected, TaskState target, Instant updatedAt) {
        int changed = jdbc.update("""
                UPDATE work_task
                   SET state=?, version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state=?
                """, target.name(), updatedAt.toEpochMilli(), id.value(), expected.name());
        return changed == 1;
    }

    private static final String NOT_PAUSED = """
            NOT EXISTS (SELECT 1 FROM work_task_control_event p
                         WHERE p.task_id=%s.id AND p.attempt_id IS NULL AND p.action='TASK_PAUSE_REQUESTED'
                           AND NOT EXISTS (SELECT 1 FROM work_task_control_event r WHERE r.id='continue-'||p.id))
            """;

    @Override
    public List<WorkTask> findReadyCandidates() {
        return jdbc.query("""
                SELECT id,task_type,state,subject_type,subject_id,required_capabilities,skill_ref,instruction,
                       repository_ref,base_revision,priority,version,instruction_revision,created_at_epoch_ms,updated_at_epoch_ms
                  FROM work_task
                 WHERE state='READY' AND lease_token IS NULL AND %s
                 ORDER BY priority DESC, created_at_epoch_ms, id
                """.formatted(NOT_PAUSED.formatted("work_task")), (rs, rowNum) -> mapTask(rs));
    }

    @Override
    public List<ReadyTaskCandidate> findReadySchedulingCandidates() {
        return jdbc.query("""
                SELECT wt.id,wt.task_type,wt.state,wt.subject_type,wt.subject_id,wt.required_capabilities,wt.skill_ref,wt.instruction,
                       wt.repository_ref,wt.base_revision,wt.priority,wt.version,wt.instruction_revision,wt.created_at_epoch_ms,wt.updated_at_epoch_ms,
                       COALESCE(active.active_leases,0) AS active_subject_leases
                  FROM work_task wt
                  LEFT JOIN (
                        SELECT subject_type,subject_id,COUNT(*) AS active_leases
                          FROM work_task
                         WHERE state IN ('CLAIMED','RUNNING')
                         GROUP BY subject_type,subject_id
                  ) active
                    ON active.subject_type=wt.subject_type AND active.subject_id=wt.subject_id
                 WHERE wt.state='READY' AND wt.lease_token IS NULL AND %s
                """.formatted(NOT_PAUSED.formatted("wt")), (rs, rowNum) -> new ReadyTaskCandidate(mapTask(rs), rs.getInt("active_subject_leases")));
    }

    @Override
    public Optional<TaskLease> claim(TaskId taskId, WorkerId workerId, LeaseToken leaseToken,
                                     Instant acquiredAt, Instant expiresAt, Instant heartbeatAt) {
        // Read the pause events after any competing pause transaction has released the task row.
        if (!lock(taskId)) return Optional.empty();
        int changed = jdbc.update("""
                UPDATE work_task
                   SET state='CLAIMED', current_worker_id=?, lease_token=?,
                       lease_acquired_at_epoch_ms=?, lease_expires_at_epoch_ms=?, lease_heartbeat_at_epoch_ms=?,
                       attempt_no=attempt_no+1, version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state='READY' AND lease_token IS NULL AND %s
                """.formatted(NOT_PAUSED.formatted("work_task")), workerId.value(), leaseToken.value(), acquiredAt.toEpochMilli(), expiresAt.toEpochMilli(),
                heartbeatAt.toEpochMilli(), acquiredAt.toEpochMilli(), taskId.value());
        return changed == 1
                ? Optional.of(new TaskLease(taskId, workerId, leaseToken, acquiredAt, expiresAt, heartbeatAt))
                : Optional.empty();
    }

    @Override
    public Optional<TaskLease> findLease(TaskId taskId) {
        return jdbc.query("""
                SELECT current_worker_id,lease_token,lease_acquired_at_epoch_ms,
                       lease_expires_at_epoch_ms,lease_heartbeat_at_epoch_ms
                  FROM work_task WHERE id=? AND lease_token IS NOT NULL
                """, rs -> rs.next() ? Optional.of(new TaskLease(
                        taskId,
                        new WorkerId(rs.getString("current_worker_id")),
                        new LeaseToken(rs.getString("lease_token")),
                        Instant.ofEpochMilli(rs.getLong("lease_acquired_at_epoch_ms")),
                        Instant.ofEpochMilli(rs.getLong("lease_expires_at_epoch_ms")),
                        Instant.ofEpochMilli(rs.getLong("lease_heartbeat_at_epoch_ms"))))
                        : Optional.empty(), taskId.value());
    }

    @Override
    public boolean start(TaskId taskId, WorkerId workerId, LeaseToken leaseToken, Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET state='RUNNING', version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state='CLAIMED' AND current_worker_id=? AND lease_token=?
                   AND lease_expires_at_epoch_ms>?
                   AND instruction_revision=(SELECT instruction_revision FROM execution_attempt
                                               WHERE lease_token=? AND worker_id=? AND state='CLAIMED')
                """, updatedAt.toEpochMilli(), taskId.value(), workerId.value(), leaseToken.value(),
                updatedAt.toEpochMilli(), leaseToken.value(), workerId.value()) == 1;
    }

    @Override
    public boolean pinBaselineOwned(TaskId taskId,WorkerId workerId,LeaseToken leaseToken,String revision,Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task SET base_revision=?,version=version+1,updated_at_epoch_ms=?
                 WHERE id=? AND state='RUNNING' AND current_worker_id=? AND lease_token=? AND lease_expires_at_epoch_ms>?
                   AND (base_revision IS NULL OR base_revision=?)
                   AND instruction_revision=(SELECT instruction_revision FROM execution_attempt WHERE lease_token=? AND worker_id=? AND state='RUNNING')
                """,revision,updatedAt.toEpochMilli(),taskId.value(),workerId.value(),leaseToken.value(),updatedAt.toEpochMilli(),revision,leaseToken.value(),workerId.value())==1;
    }

    @Override
    public boolean heartbeatLease(TaskId taskId, WorkerId workerId, LeaseToken leaseToken,
                                  Instant heartbeatAt, Instant expiresAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET lease_heartbeat_at_epoch_ms=?, lease_expires_at_epoch_ms=?,
                       version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state IN ('CLAIMED','RUNNING','YIELDING')
                   AND current_worker_id=? AND lease_token=? AND lease_expires_at_epoch_ms>?
                   AND EXISTS (SELECT 1 FROM execution_attempt ea
                                WHERE ea.lease_token=work_task.lease_token
                                  AND ea.worker_id=work_task.current_worker_id AND ea.state IN ('CLAIMED','RUNNING')
                                  AND (ea.instruction_revision=work_task.instruction_revision
                                       OR ea.stop_requested_at_epoch_ms IS NOT NULL))
                """, heartbeatAt.toEpochMilli(), expiresAt.toEpochMilli(), heartbeatAt.toEpochMilli(), taskId.value(),
                workerId.value(), leaseToken.value(), heartbeatAt.toEpochMilli()) == 1;
    }

    @Override
    public boolean completeOwned(TaskId taskId, WorkerId workerId, LeaseToken leaseToken, Instant updatedAt) {
        return terminalTransition(taskId, workerId, leaseToken, TaskState.COMPLETED, updatedAt);
    }

    @Override
    public boolean failOwned(TaskId taskId, WorkerId workerId, LeaseToken leaseToken, Instant updatedAt) {
        return terminalTransition(taskId, workerId, leaseToken, TaskState.FAILED, updatedAt);
    }

    private boolean terminalTransition(TaskId taskId, WorkerId workerId, LeaseToken leaseToken,
                                       TaskState target, Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET state=?, current_worker_id=NULL, lease_token=NULL,
                       lease_acquired_at_epoch_ms=NULL, lease_expires_at_epoch_ms=NULL, lease_heartbeat_at_epoch_ms=NULL,
                       version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state='RUNNING' AND current_worker_id=? AND lease_token=?
                   AND lease_expires_at_epoch_ms>?
                   AND EXISTS (SELECT 1 FROM execution_attempt ea
                                WHERE ea.lease_token=work_task.lease_token
                                  AND ea.worker_id=work_task.current_worker_id
                                  AND ea.instruction_revision=work_task.instruction_revision
                                  AND ea.stop_requested_at_epoch_ms IS NULL)
                """, target.name(), updatedAt.toEpochMilli(), taskId.value(), workerId.value(), leaseToken.value(),
                updatedAt.toEpochMilli()) == 1;
    }

    @Override
    public List<ExpiredLease> findExpiredLeases(Instant now, int limit) {
        if (limit < 1) return List.of();
        return jdbc.query("""
                SELECT id,current_worker_id,lease_token
                  FROM work_task
                 WHERE state IN ('CLAIMED','RUNNING','YIELDING')
                   AND lease_token IS NOT NULL AND lease_expires_at_epoch_ms<=?
                   AND NOT (state='RUNNING' AND subject_type='user-task'
                            AND NOT EXISTS (SELECT 1 FROM execution_context x WHERE x.task_id=work_task.id)
                            AND EXISTS (SELECT 1 FROM execution_attempt a JOIN work_task_control_event c
                                          ON c.attempt_id=a.id AND c.task_id=a.task_id AND c.action='TASK_RESUME_ENABLED'
                                         WHERE a.task_id=work_task.id AND a.lease_token=work_task.lease_token))
                   AND (EXISTS (SELECT 1 FROM execution_context x WHERE x.task_id=work_task.id) OR subject_type='workflow-recommendation' OR NOT EXISTS (SELECT 1 FROM execution_attempt ea
                                    WHERE ea.lease_token=work_task.lease_token
                                      AND ea.stop_requested_at_epoch_ms IS NOT NULL))
                 ORDER BY lease_expires_at_epoch_ms,id
                 LIMIT ?
                """, (rs, rowNum) -> new ExpiredLease(
                        new TaskId(rs.getString("id")),
                        new WorkerId(rs.getString("current_worker_id")),
                        new LeaseToken(rs.getString("lease_token"))),
                now.toEpochMilli(), limit);
    }

    @Override
    public boolean requeueExpired(TaskId taskId, WorkerId workerId, LeaseToken leaseToken, Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET state=CASE
                           WHEN subject_type='workflow-recommendation' THEN 'FAILED'
                           WHEN %s THEN 'FAILED'
                           ELSE 'READY' END,
                       current_worker_id=NULL, lease_token=NULL,
                       lease_acquired_at_epoch_ms=NULL, lease_expires_at_epoch_ms=NULL, lease_heartbeat_at_epoch_ms=NULL,
                       version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state IN ('CLAIMED','RUNNING')
                   AND current_worker_id=? AND lease_token=? AND lease_expires_at_epoch_ms<=?
                   AND (subject_type='workflow-recommendation' OR NOT EXISTS (SELECT 1 FROM execution_attempt ea
                                    WHERE ea.lease_token=work_task.lease_token
                                      AND ea.stop_requested_at_epoch_ms IS NOT NULL))
                """.formatted(RUNNING_EVENT), updatedAt.toEpochMilli(), taskId.value(), workerId.value(), leaseToken.value(),
                updatedAt.toEpochMilli()) == 1;
    }

    @Override
    public boolean requeueOwnedForPause(TaskId taskId, WorkerId workerId, LeaseToken leaseToken, Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET state='READY', current_worker_id=NULL, lease_token=NULL,
                       lease_acquired_at_epoch_ms=NULL, lease_expires_at_epoch_ms=NULL, lease_heartbeat_at_epoch_ms=NULL,
                       version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state IN ('CLAIMED','RUNNING')
                   AND current_worker_id=? AND lease_token=?
                """, updatedAt.toEpochMilli(), taskId.value(), workerId.value(), leaseToken.value()) == 1;
    }

    @Override
    public boolean cancelOwned(TaskId taskId, WorkerId workerId, LeaseToken leaseToken, Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET state='CANCELLED', current_worker_id=NULL, lease_token=NULL,
                       lease_acquired_at_epoch_ms=NULL, lease_expires_at_epoch_ms=NULL, lease_heartbeat_at_epoch_ms=NULL,
                       version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state IN ('CLAIMED','RUNNING')
                   AND current_worker_id=? AND lease_token=?
                """, updatedAt.toEpochMilli(), taskId.value(), workerId.value(), leaseToken.value()) == 1;
    }

    @Override
    public boolean cancelInactive(TaskId taskId, TaskState expected, Instant updatedAt) {
        if (expected == TaskState.CLAIMED || expected == TaskState.RUNNING) {
            throw new IllegalArgumentException("active task cancellation requires lease ownership");
        }
        return jdbc.update("""
                UPDATE work_task
                   SET state='CANCELLED', version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state=? AND current_worker_id IS NULL AND lease_token IS NULL
                """, updatedAt.toEpochMilli(), taskId.value(), expected.name()) == 1;
    }

    @Override
    public boolean retryFailed(TaskId taskId, Instant updatedAt) {
        return jdbc.update("""
                UPDATE work_task
                   SET state='READY', version=version+1, updated_at_epoch_ms=?
                 WHERE id=? AND state='FAILED'
                   AND current_worker_id IS NULL AND lease_token IS NULL
                """, updatedAt.toEpochMilli(), taskId.value()) == 1;
    }

    @Override
    public int attemptNo(TaskId taskId) {
        Integer attemptNo = jdbc.queryForObject("SELECT attempt_no FROM work_task WHERE id=?", Integer.class, taskId.value());
        if (attemptNo == null) throw new IllegalStateException("task not found: " + taskId.value());
        return attemptNo;
    }

    private void insertInitialRevision(WorkTask task) {
        jdbc.update("""
                INSERT INTO work_task_instruction_revision(
                    task_id, revision, instruction, actor, reason, predecessor_revision, created_at_epoch_ms
                ) VALUES(?,1,?,'system:task-service','Initial task instruction',NULL,?)
                """, task.id().value(), task.instruction(), task.createdAt().toEpochMilli());
    }

    private static Integer nullableInteger(java.sql.ResultSet rs, String column) throws SQLException {
        Number value = (Number) rs.getObject(column);
        return value == null ? null : value.intValue();
    }

    private static WorkTask mapTask(java.sql.ResultSet rs) throws SQLException {
        return new WorkTask(
                new TaskId(rs.getString("id")),
                TaskType.valueOf(rs.getString("task_type")),
                TaskState.valueOf(rs.getString("state")),
                rs.getString("subject_type"),
                rs.getString("subject_id"),
                CapabilitySetCodec.decode(rs.getString("required_capabilities")),
                rs.getString("skill_ref"),
                rs.getString("instruction"),
                rs.getInt("instruction_revision"),
                rs.getString("repository_ref"),
                rs.getString("base_revision"),
                new TaskPriority(rs.getInt("priority")),
                rs.getLong("version"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_ms")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_ms")));
    }
}
