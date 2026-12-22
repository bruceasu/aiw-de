package me.asu.aidev.delivery.jenkins;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
final class JenkinsDelivery {
    record Settings(boolean enabled, String folder, String repository, String branch, String scriptPath) {}
    record Operation(String id, String requestId, String job, String jobUrl, String kind, String taskId, String revision,
                     String state, Long queueId, Long buildNumber, String buildResult, String evidence,
                     long createdAt, long updatedAt) {}

    private static final String COLUMNS = """
            id,request_id,connection_key,job_name,kind,task_id,revision,state,queue_id,build_number,
            build_result,evidence,created_ms,updated_ms
            """;
    private static final Set<String> FINAL_RESULTS = Set.of("SUCCESS", "FAILURE", "UNSTABLE", "ABORTED", "NOT_BUILT");
    private record Sender(String host, long pid, Long startedAt) {}

    private final JdbcTemplate jdbc;
    private final JenkinsClient jenkins;
    private final TransactionTemplate transaction;
    private final Sender sender;

    JenkinsDelivery(JdbcTemplate jdbc, JenkinsClient jenkins,
                    PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.jenkins = jenkins;
        this.transaction = new TransactionTemplate(transactions);
        ProcessHandle process = ProcessHandle.current();
        sender = new Sender(senderHost(), process.pid(),
                process.info().startInstant().map(java.time.Instant::toEpochMilli).orElse(null));
    }

    Settings settings() {
        return new Settings(jenkins.enabled(), jenkins.folder(), jenkins.repository(), jenkins.branch(), jenkins.scriptPath());
    }

    List<String> targets(String owner) {
        return jdbc.queryForList("""
                SELECT job_name FROM jenkins_delivery_target
                 WHERE owner=? AND connection_key=? ORDER BY job_name
                """, String.class, owner, jenkins.key());
    }

    List<Operation> operations(String owner, String taskId) {
        if (taskId != null) requireVisibleExecution(taskId, owner);
        return jdbc.query("SELECT " + COLUMNS + """
                 FROM jenkins_delivery_operation
                 WHERE owner=? AND (?='' OR task_id=?) ORDER BY created_ms DESC, id DESC LIMIT 50
                """, this::operation, owner, Objects.toString(taskId, ""), Objects.toString(taskId, ""));
    }

    String register(String owner, String job) {
        requireConnection();
        JenkinsClient.checkName(job);
        try {
            var found = jenkins.jobInfo(job);
            if (found == null) throw new NoSuchElementException("Jenkins Job not found");
            if (!JenkinsClient.supportsDelivery(found))
                throw new IllegalArgumentException("Jenkins Job needs RELEASE_REF and AIW_OPERATION_ID parameters");
            bind(owner, job);
            return job;
        } catch (IOException unavailable) {
            throw new IllegalStateException("Could not verify the Jenkins Job");
        }
    }

    Operation create(String owner, String requestId, String job) {
        requireConnection();
        JenkinsClient.checkName(job);
        return submit(owner, requestId, job, "CREATE", null, null);
    }

    Operation build(String owner, String requestId, String job, String taskId, String revision) {
        requireConnection();
        JenkinsClient.checkName(job);
        revision = requireRevision(revision);
        if (taskId == null || taskId.isBlank()) throw new IllegalArgumentException("A completed task is required");
        requireVisibleExecution(taskId, owner);
        var existing = byRequest(owner, requestId);
        if (existing != null) return sameRequest(existing, job, "BUILD", taskId, revision);
        if (!targets(owner).contains(job)) throw new IllegalArgumentException("Register the Jenkins Job first");
        if (jdbc.queryForList("""
                SELECT id FROM workflow_execution WHERE id=? AND actor=? AND state='COMPLETED'
                """, String.class, taskId, owner).isEmpty()) {
            throw new IllegalStateException("The task must be completed before release");
        }
        return submit(owner, requestId, job, "BUILD", taskId, revision);
    }

    private Operation submit(String owner, String requestId, String job, String kind, String task, String revision) {
        checkId(requestId);
        String operationId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        int inserted = jdbc.update("""
                INSERT INTO jenkins_delivery_operation
                    (id,owner,request_id,connection_key,job_name,kind,task_id,revision,state,
                     writer_host,writer_pid,writer_started_ms,created_ms,updated_ms)
                VALUES (?,?,?,?,?,?,?,?,'SUBMITTING',?,?,?,?,?) ON CONFLICT DO NOTHING
                """, operationId, owner, requestId, jenkins.key(), job, kind, task, revision,
                sender.host(), sender.pid(), sender.startedAt(), now, now);
        if (inserted == 0) {
            var existing = byRequest(owner, requestId);
            if (existing != null) return sameRequest(existing, job, kind, task, revision);
            throw new IllegalStateException("This Jenkins Job already has an unsettled operation");
        }
        Operation op = get(owner, operationId);
        try {
            if (kind.equals("CREATE")) {
                if (jenkins.jobInfo(job) != null) {
                    change(op, "REJECTED", null, null, "JOB_ALREADY_EXISTS", null);
                } else {
                    var response = jenkins.create(job, marker(op));
                    if (response.status() == 200 || response.status() == 201) {
                        readCreated(owner, op);
                    } else {
                        rejectOrUnknown(op, response.status());
                    }
                }
            } else {
                var found = jenkins.jobInfo(job);
                if (found == null || !JenkinsClient.supportsDelivery(found)) {
                    change(op, "REJECTED", null, null, "JOB_PARAMETERS_MISSING", null);
                } else {
                    var response = jenkins.trigger(job, revision, op.id());
                    Long queueId = jenkins.queueId(response);
                    if (queueId == null) rejectOrUnknown(op, response.status());
                    else attachQueue(op, queueId);
                }
            }
        } catch (IOException error) {
            change(op, "UNKNOWN", null, null, null, null);
        }
        return get(owner, operationId);
    }

    Operation refresh(String owner, String id) {
        Operation op = current(owner, id);
        if ("SUBMITTING".equals(op.state()) && senderStopped(op.id())) {
            change(op, "UNKNOWN", null, null, null, null);
            op = get(owner, id);
        }
        if (!Set.of("UNKNOWN", "QUEUED", "BUILDING").contains(op.state())) return op;
        try {
            if ("CREATE".equals(op.kind())) readCreated(owner, op);
            else if (op.queueId() != null) readQueue(op, op.queueId(), false);
        } catch (IOException unavailable) {
            throw new IllegalStateException("Could not refresh the Jenkins operation");
        }
        return get(owner, id);
    }

    private boolean senderStopped(String id) {
        var original = jdbc.queryForObject("""
                SELECT writer_host,writer_pid,writer_started_ms FROM jenkins_delivery_operation WHERE id=?
                """, (rs,row) -> new Sender(rs.getString(1), rs.getLong(2), nullableLong(rs, "writer_started_ms")), id);
        if (original == null || sender.host() == null || !sender.host().equals(original.host()) || original.startedAt() == null)
            return false;
        var process = ProcessHandle.of(original.pid());
        if (process.isEmpty()) return true;
        return process.get().info().startInstant().map(start -> start.toEpochMilli() != original.startedAt()).orElse(false);
    }

    private static String senderHost() {
        String windows = System.getenv("COMPUTERNAME");
        if (windows != null && !windows.isBlank()) return windows;
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of("/proc/sys/kernel/random/boot_id")).strip()
                    + "/" + java.nio.file.Files.readSymbolicLink(java.nio.file.Path.of("/proc/self/ns/pid"));
        } catch (IOException unavailable) {
            return null;
        }
    }

    Operation recoverQueue(String owner, String id, long queueId) {
        Operation op = current(owner, id);
        if (!"BUILD".equals(op.kind()) || !"UNKNOWN".equals(op.state()) || op.queueId() != null || queueId < 1) {
            throw new IllegalStateException("Only an unknown build submission without a queue can be reconciled");
        }
        try {
            readQueue(op, queueId, true);
            return get(owner, id);
        } catch (IOException unavailable) {
            throw new IllegalStateException("Could not verify the Jenkins queue item");
        }
    }

    Operation confirmNoEffect(String owner, String id, String evidence) {
        Operation op = current(owner, id);
        if (!"UNKNOWN".equals(op.state()))
            throw new IllegalStateException("Only an unknown submission can be closed this way");
        evidence = requireEvidence(evidence);
        if ("CREATE".equals(op.kind())) {
            try {
                if (jenkins.jobInfo(op.job()) != null) return refresh(owner, id);
            } catch (IOException unavailable) {
                throw new IllegalStateException("Could not verify whether the Jenkins Job exists");
            }
        }
        change(op, "NO_EFFECT", op.queueId(), op.buildNumber(), null, evidence);
        return get(owner, id);
    }

    Operation verifyDeployment(String owner, String id, String deployedRevision, String evidence) {
        Operation op = current(owner, id);
        if (!"BUILD_SUCCEEDED".equals(op.state()) || !Objects.equals(op.revision(), requireRevision(deployedRevision))) {
            throw new IllegalStateException("Verify the successful build and its exact deployed revision");
        }
        change(op, "DEPLOYMENT_VERIFIED", op.queueId(), op.buildNumber(), op.buildResult(), requireEvidence(evidence));
        return get(owner, id);
    }

    private void readCreated(String owner, Operation op) throws IOException {
        var found = jenkins.jobInfo(op.job());
        if (found != null && marker(op).equals(found.get("description")) && JenkinsClient.supportsDelivery(found)) {
            transaction.executeWithoutResult(status -> {
                if (change(op, "CREATED", null, null, null, null)) bind(owner, op.job());
            });
        } else if ("SUBMITTING".equals(op.state())) {
            change(op, "UNKNOWN", null, null, null, null);
        } else if (found != null && !marker(op).equals(found.get("description"))) {
            change(op, "REJECTED", null, null, "JOB_ALREADY_EXISTS", null);
        }
    }

    private void readQueue(Operation op, long queueId, boolean recover) throws IOException {
        Long buildNumber = op.buildNumber();
        if (buildNumber == null) {
            var item = jenkins.queue(queueId);
            if (item == null) {
                buildNumber = jenkins.findBuild(op.job(), queueId);
                if (buildNumber == null && !recover) change(op, "UNKNOWN", queueId, null, null, null);
            } else {
                if (JenkinsClient.number(item.get("id")) != queueId || !(item.get("task") instanceof Map<?, ?> task)
                        || !jenkins.matchesJob(task.get("url"), op.job())) {
                    if (recover) throw new IllegalStateException("Queue item belongs to another Jenkins Job");
                    change(op, "UNKNOWN", queueId, null, null, null);
                    return;
                }
                if (Boolean.TRUE.equals(item.get("cancelled"))) {
                    if (recover) throw new IllegalStateException("A cancelled queue item cannot identify an unknown submission");
                    change(op, "CANCELLED", queueId, null, null, null);
                    return;
                }
                if (item.get("executable") instanceof Map<?, ?> executable
                        && JenkinsClient.number(executable.get("number")) > 0) {
                    buildNumber = JenkinsClient.number(executable.get("number"));
                }
            }
        }
        if (buildNumber == null) {
            if (recover) throw new IllegalStateException("Wait for the queue item to identify a build and its version");
            return;
        }
        var build = jenkins.build(op.job(), buildNumber);
        if (build == null || JenkinsClient.number(build.get("queueId")) != queueId
                || JenkinsClient.number(build.get("number")) != buildNumber || !jenkins.matchesOperation(build, op.revision(), op.id())) {
            if (recover) throw new IllegalStateException("Build does not match the original Job, queue and version");
            change(op, "UNKNOWN", queueId, buildNumber, null, null);
            return;
        }
        Object result = build.get("result");
        String state = Boolean.TRUE.equals(build.get("building")) ? "BUILDING"
                : Boolean.FALSE.equals(build.get("building")) && result instanceof String outcome && FINAL_RESULTS.contains(outcome)
                  ? ("SUCCESS".equals(outcome) ? "BUILD_SUCCEEDED" : "BUILD_FAILED") : "UNKNOWN";
        if (recover && queueInUse(queueId, op.id())) throw new IllegalStateException("Queue item is already recorded");
        change(op, state, queueId, buildNumber, "BUILDING".equals(state) || "UNKNOWN".equals(state) ? null : (String) result, null);
    }

    private void attachQueue(Operation op, long queueId) {
        if (queueInUse(queueId, op.id())) change(op, "UNKNOWN", null, null, "QUEUE_ALREADY_RECORDED", null);
        else change(op, "QUEUED", queueId, null, null, null);
    }

    private boolean queueInUse(long queueId, String id) {
        return !jdbc.queryForList("""
                SELECT id FROM jenkins_delivery_operation WHERE connection_key=? AND queue_id=? AND id<>?
                """, String.class, jenkins.key(), queueId, id).isEmpty();
    }

    private void rejectOrUnknown(Operation op, int status) {
        boolean rejected = status == 401 || status == 403;
        change(op, rejected ? "REJECTED" : "UNKNOWN", null, null, "HTTP_" + status, null);
    }

    private boolean change(Operation op, String state, Long queue, Long build, String result, String evidence) {
        if (state.equals(op.state()) && Objects.equals(queue, op.queueId()) && Objects.equals(build, op.buildNumber())
                && Objects.equals(result, op.buildResult()) && Objects.equals(evidence, op.evidence())) return true;
        try {
            return jdbc.update("""
                    UPDATE jenkins_delivery_operation
                       SET state=?,queue_id=?,build_number=?,build_result=?,evidence=?,
                           updated_ms=CASE WHEN updated_ms>=? THEN updated_ms+1 ELSE ? END
                     WHERE id=? AND state=? AND updated_ms=?
                    """, state, queue, build, result, evidence, System.currentTimeMillis(), System.currentTimeMillis(),
                    op.id(), op.state(), op.updatedAt()) == 1;
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            throw new IllegalStateException("Queue item is already recorded");
        }
    }

    private Operation current(String owner, String id) {
        requireConnection();
        var op = get(owner, id);
        if (jdbc.queryForList("SELECT id FROM jenkins_delivery_operation WHERE id=? AND connection_key=?",
                String.class, id, jenkins.key()).isEmpty()) throw new IllegalStateException("Operation belongs to a different Jenkins connection");
        return op;
    }

    private Operation get(String owner, String id) {
        checkId(id);
        return jdbc.query("SELECT " + COLUMNS + " FROM jenkins_delivery_operation WHERE owner=? AND id=?",
                this::operation, owner, id).stream().findFirst().orElseThrow();
    }

    private Operation byRequest(String owner, String request) {
        checkId(request);
        return jdbc.query("SELECT " + COLUMNS + " FROM jenkins_delivery_operation WHERE owner=? AND request_id=?",
                this::operation, owner, request).stream().findFirst().orElse(null);
    }

    private Operation sameRequest(Operation op, String job, String kind, String task, String revision) {
        if (!op.kind().equals(kind) || !op.job().equals(job) || !Objects.equals(op.taskId(), task)
                || !Objects.equals(op.revision(), revision))
            throw new IllegalStateException("Request ID is already used with different inputs");
        return op;
    }

    private void bind(String owner, String job) {
        jdbc.update("""
                INSERT INTO jenkins_delivery_target(owner,connection_key,job_name,registered_ms) VALUES (?,?,?,?)
                ON CONFLICT DO NOTHING
                """, owner, jenkins.key(), job, System.currentTimeMillis());
    }

    private Operation operation(ResultSet rs, int row) throws SQLException {
        String job = rs.getString("job_name");
        String url = jenkins.enabled() && jenkins.key().equals(rs.getString("connection_key")) ? jenkins.jobUrl(job).toString() : null;
        return new Operation(rs.getString("id"), rs.getString("request_id"), job, url, rs.getString("kind"),
                rs.getString("task_id"), rs.getString("revision"), rs.getString("state"), nullableLong(rs, "queue_id"),
                nullableLong(rs, "build_number"), rs.getString("build_result"), rs.getString("evidence"),
                rs.getLong("created_ms"), rs.getLong("updated_ms"));
    }

    private static Long nullableLong(ResultSet rs, String name) throws SQLException {
        long value = rs.getLong(name);
        return rs.wasNull() ? null : value;
    }

    private static String requireRevision(String value) {
        if (value == null || !value.matches("(?:[a-f0-9]{40}|[a-f0-9]{64})"))
            throw new IllegalArgumentException("Enter the complete Git commit SHA");
        return value;
    }

    private static void checkId(String id) {
        if (id == null || !id.matches("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}"))
            throw new IllegalArgumentException("A UUID request or operation ID is required");
    }

    private static String requireEvidence(String value) {
        if (value == null || value.isBlank() || value.length() > 1000 || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Enter the evidence reference");
        return value.strip();
    }

    private static String marker(Operation op) { return "AIW:DE test delivery " + op.id(); }

    private void requireConnection() {
        if (!jenkins.enabled()) throw new IllegalStateException("Jenkins test connection is not configured");
    }
    private void requireVisibleExecution(String taskId, String owner) {
        if (jdbc.queryForList("""
                SELECT e.id FROM workflow_execution e WHERE e.id=? AND e.actor=?
                  AND NOT (e.definition_id IS NULL AND EXISTS (
                    SELECT 1 FROM web_console_plan_archive a WHERE a.plan_id=e.id AND a.delete_after_epoch_ms<=?
                  ))
                """, String.class, taskId, owner, System.currentTimeMillis()).isEmpty()) {
            throw new java.util.NoSuchElementException("Execution not found");
        }
    }
}
