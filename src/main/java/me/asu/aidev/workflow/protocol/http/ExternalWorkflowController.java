package me.asu.aidev.workflow.protocol.http;

import jakarta.servlet.http.HttpSession;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.port.WorkTaskRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Generic, bounded DAG submission for independently implemented workflows. */
@RestController
@RequestMapping("/api/r1/workflows")
@ConditionalOnProperty(prefix = "aiwde.external-workflow", name = "enabled", havingValue = "true")
public class ExternalWorkflowController {
    private final WorkTaskService taskService;
    private final WorkTaskRepository tasks;
    private final AuthorityRepository db;
    private final WebConsoleSecurityService security;
    private final String submissionToken;
    private final String requestToken;

    public ExternalWorkflowController(WorkTaskService taskService, WorkTaskRepository tasks,
                                      AuthorityRepository db, WebConsoleSecurityService security,
                                      @Value("${AIW_EXTERNAL_WORKFLOW_TOKEN:}") String submissionToken,
                                      @Value("${AIW_EXTERNAL_WORKFLOW_REQUEST_TOKEN:}") String requestToken) {
        this.taskService = taskService;
        this.tasks = tasks;
        this.db = db;
        this.security = security;
        this.submissionToken = submissionToken;
        this.requestToken = requestToken;
        if (!requestToken.isBlank() && requestToken.equals(submissionToken)) {
            throw new IllegalArgumentException("workflow request and submission tokens must differ");
        }
    }

    /** Accept an opaque workflow request; its intake Worker proposes the fixed steps. */
    @PostMapping("/{workflowId}/requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public StartResponse request(@PathVariable String workflowId,
                                 @RequestHeader("X-Workflow-Token") String token,
                                 @RequestHeader(value = "Idempotency-Key", required = false) String eventId,
                                 @RequestBody IntakeRequest request) {
        authorizeRequest(token);
        validateWorkflowId(workflowId);
        if (request.capability() == null || !request.capability().matches("[a-z][a-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("invalid intake capability");
        }
        if (request.instruction() == null || request.instruction().length() > 16_384) {
            throw new IllegalArgumentException("invalid intake instruction");
        }
        return submit(workflowId, "REQUEST", eventId, request, runId ->
                taskService.create(new CreateWorkTaskCommand(
                        new TaskId(runId + "~intake"), TaskType.EXTERNAL_WORK, workflowId, runId,
                        Set.of(request.capability()), request.capability(), request.instruction(),
                        null, null, TaskPriority.NORMAL, Set.of())));
    }

    // Reserve the event and create all its tasks in one transaction. A retry reads the original
    // receipt even if the task has since been edited, completed, or stopped.
    private StartResponse submit(String workflowId, String kind, String eventId, Object request, Consumer<String> create) {
        String runId = "WF-" + UUID.randomUUID().toString().replace("-", "");
        if (eventId != null) {
            if (!eventId.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
                throw new IllegalArgumentException("Invalid Idempotency-Key");
            }
            String key = AuthorityRepository.hash(eventId);
            String digest = AuthorityRepository.hash(db.encode(request));
            int inserted = db.jdbc().update("""
                    INSERT INTO external_workflow_receipt
                        (run_id, workflow_id, entry_kind, event_digest, request_digest, created_ms)
                    VALUES (?,?,?,?,?,?)
                    ON CONFLICT (workflow_id, entry_kind, event_digest) DO NOTHING
                    """, runId, workflowId, kind, key, digest, System.currentTimeMillis());
            if (inserted == 0) {
                var previous = db.jdbc().queryForMap("""
                        SELECT run_id, request_digest FROM external_workflow_receipt
                        WHERE workflow_id=? AND entry_kind=? AND event_digest=?
                        """, workflowId, kind, key);
                if (!digest.equals(previous.get("request_digest"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key already used for different work");
                }
                return new StartResponse(workflowId, (String) previous.get("run_id"));
            }
        }
        create.accept(runId);
        return new StartResponse(workflowId, runId);
    }

    /** Materialize the reviewed intake Worker's plan under the existing run. */
    @PostMapping("/{workflowId}/runs/{runId}/steps")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public StartResponse addSteps(@PathVariable String workflowId, @PathVariable String runId,
                                  @RequestHeader("X-Workflow-Token") String token,
                                  @RequestBody StartRequest request) {
        authorize(token);
        validateWorkflowId(workflowId);
        TaskId intakeId = new TaskId(runId + "~intake");
        if (!tasks.lock(intakeId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        WorkTask intake = tasks.find(intakeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!intake.subjectType().equals(workflowId) || !intake.subjectId().equals(runId)
                || intake.type() != TaskType.EXTERNAL_WORK) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var receipts = db.jdbc().queryForList("""
                SELECT entry_kind, steps_digest FROM external_workflow_receipt WHERE workflow_id=? AND run_id=?
                """, workflowId, runId);
        String digest = null;
        if (!receipts.isEmpty()) {
            var receipt = receipts.getFirst();
            if (!"REQUEST".equals(receipt.get("entry_kind"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A directly submitted plan is already fixed");
            }
            digest = AuthorityRepository.hash(db.encode(request));
            if (receipt.get("steps_digest") != null) {
                if (!digest.equals(receipt.get("steps_digest"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "The intake already has a different plan");
                }
                return new StartResponse(workflowId, runId);
            }
            if (intake.state() == TaskState.RUNNING && db.jdbc().queryForObject("""
                    SELECT COUNT(*) FROM work_task w JOIN execution_attempt a ON a.lease_token=w.lease_token
                    WHERE w.id=? AND w.lease_expires_at_epoch_ms>? AND a.state='RUNNING'
                      AND a.stop_requested_at_epoch_ms IS NULL
                    """, Integer.class, intakeId.value(), System.currentTimeMillis()) == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Intake lease expired or stop was requested");
            }
        }
        if (intake.state() != TaskState.RUNNING && intake.state() != TaskState.COMPLETED) {
            throw new IllegalArgumentException("intake task must be running or completed");
        }
        createSteps(workflowId, runId, request, true);
        if (digest != null) {
            db.jdbc().update("UPDATE external_workflow_receipt SET steps_digest=? WHERE run_id=?", digest, runId);
        }
        return new StartResponse(workflowId, runId);
    }

    @PostMapping("/{workflowId}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public StartResponse start(@PathVariable String workflowId,
                               @RequestHeader("X-Workflow-Token") String token,
                               @RequestHeader(value = "Idempotency-Key", required = false) String eventId,
                               @RequestBody StartRequest request) {
        authorize(token);
        validateWorkflowId(workflowId);
        return submit(workflowId, "RUN", eventId, request, runId -> createSteps(workflowId, runId, request, false));
    }

    private void createSteps(String workflowId, String runId, StartRequest request, boolean afterIntake) {
        if (request == null || request.steps() == null || request.steps().isEmpty() || request.steps().size() > 32) {
            throw new IllegalArgumentException("steps must contain 1 to 32 items");
        }
        Set<String> seen = new HashSet<>();
        for (Step step : request.steps()) {
            if (step == null || step.key() == null || !step.key().matches("[a-z][a-z0-9._-]{0,31}")) {
                throw new IllegalArgumentException("invalid step key");
            }
            if (!seen.add(step.key())) throw new IllegalArgumentException("duplicate step key: " + step.key());
            if (afterIntake && step.key().equals("intake")) {
                throw new IllegalArgumentException("intake is a reserved step key");
            }
            if (step.capability() == null || !step.capability().matches("[a-z][a-z0-9._-]{0,63}")) {
                throw new IllegalArgumentException("invalid step capability");
            }
            if (step.instruction() == null || step.instruction().length() > 16_384) {
                throw new IllegalArgumentException("invalid step instruction");
            }
            if (step.dependsOn() != null && step.dependsOn().stream().anyMatch(java.util.Objects::isNull)) {
                throw new IllegalArgumentException("dependency key is null");
            }
            Set<String> predecessors = step.dependsOn() == null ? Set.of() : Set.copyOf(step.dependsOn());
            if (!seen.containsAll(predecessors) || predecessors.contains(step.key())) {
                throw new IllegalArgumentException("steps must be ordered after their dependencies");
            }
            Set<TaskId> dependencies = predecessors.stream()
                    .map(key -> new TaskId(runId + "~" + key)).collect(java.util.stream.Collectors.toSet());
            if (afterIntake && dependencies.isEmpty()) dependencies.add(new TaskId(runId + "~intake"));
            var command = new CreateWorkTaskCommand(
                    new TaskId(runId + "~" + step.key()), TaskType.EXTERNAL_WORK,
                    workflowId, runId, Set.of(step.capability()), step.capability(), step.instruction(),
                    step.repositoryRef(), step.baseRevision(), TaskPriority.NORMAL, dependencies);
            if (afterIntake) taskService.createIfAbsent(command);
            else taskService.create(command);
        }
    }

    @GetMapping("/{workflowId}/runs/{runId}")
    public ResponseEntity<StatusResponse> status(@PathVariable String workflowId, @PathVariable String runId,
                                                @RequestHeader("X-Workflow-Token") String token) {
        authorize(token);
        validateWorkflowId(workflowId);
        // Read the latest attempt and task together. Credentials and report text stay on the Plane.
        long now = System.currentTimeMillis();
        List<StepStatus> steps = db.jdbc().query("""
                SELECT w.id, w.state, w.lease_expires_at_epoch_ms, a.id AS attempt_id,
                       a.state AS attempt_state, a.completion_verdict
                FROM work_task w
                LEFT JOIN execution_attempt a ON a.task_id=w.id AND a.attempt_no=w.attempt_no
                WHERE w.subject_type=? AND w.subject_id=? AND w.task_type='EXTERNAL_WORK'
                ORDER BY w.id
                """, (rs, n) -> {
            String state = rs.getString("state");
            boolean unknown = "RUNNING".equals(state) && rs.getLong("lease_expires_at_epoch_ms") <= now
                    || "FAILED".equals(state) && "EXPIRED".equals(rs.getString("attempt_state"));
            return new StepStatus(rs.getString("id"), state, rs.getString("attempt_id"),
                    rs.getString("completion_verdict"), unknown);
        }, workflowId, runId);
        if (steps.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String state = steps.stream().anyMatch(step -> step.state().equals(TaskState.FAILED.name())) ? "FAILED"
                : steps.stream().allMatch(step -> step.state().equals(TaskState.COMPLETED.name())) ? "COMPLETED"
                : "RUNNING";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new StatusResponse(workflowId, runId, state, steps));
    }

    @GetMapping("/{workflowId}/runs/{runId}/attempts/{attemptId}/report")
    public ResponseEntity<Report> report(@PathVariable String workflowId, @PathVariable String runId,
                                         @PathVariable String attemptId, @RequestHeader("X-Workflow-Token") String token,
                                         HttpSession session) {
        authorize(token);
        if (!security.authenticated(session)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (!security.role(session).canAdmin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        validateWorkflowId(workflowId);
        var reports = db.jdbc().query("""
                SELECT w.id, a.completion_verdict, a.completion_summary
                FROM external_workflow_receipt r
                JOIN work_task w ON w.subject_type=r.workflow_id AND w.subject_id=r.run_id
                JOIN execution_attempt a ON a.task_id=w.id AND a.attempt_no=w.attempt_no
                WHERE r.workflow_id=? AND r.run_id=? AND a.id=? AND w.task_type='EXTERNAL_WORK'
                  AND w.state='COMPLETED' AND a.state='COMPLETED' AND a.completion_summary IS NOT NULL
                """, (rs, n) -> new Report(rs.getString("id"), attemptId,
                rs.getString("completion_verdict"), rs.getString("completion_summary")), workflowId, runId, attemptId);
        if (reports.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.getFirst());
    }

    private void authorize(String supplied) {
        authorizeToken(submissionToken, supplied);
    }

    private void authorizeRequest(String supplied) {
        authorizeToken(requestToken, supplied);
    }

    private static void authorizeToken(String expected, String supplied) {
        if (expected.isBlank() || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private static void validateWorkflowId(String value) {
        if (!value.matches("[a-z][a-z0-9-]{1,40}@v[0-9]{1,4}")) {
            throw new IllegalArgumentException("invalid workflow id");
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<String> badRequest(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(error.getMessage());
    }

    public record StartRequest(List<Step> steps) {}
    public record IntakeRequest(String capability, String instruction) {}
    public record Step(String key, String capability, String instruction,
                       String repositoryRef, String baseRevision, List<String> dependsOn) {}
    public record StartResponse(String workflowId, String runId) {}
    public record StepStatus(String taskId, String state, String attemptId, String verdict, boolean outcomeUnknown) {}
    public record Report(String taskId, String attemptId, String verdict, String summary) {}
    public record StatusResponse(String workflowId, String runId, String state, List<StepStatus> steps) {}
}
