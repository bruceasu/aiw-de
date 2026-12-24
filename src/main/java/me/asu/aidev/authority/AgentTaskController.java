package me.asu.aidev.authority;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.port.WorkTaskRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/r1/authority/tasks")
public class AgentTaskController {
    private static final Set<String> CREATE_FIELDS = Set.of("requestId", "instruction", "acceptance");

    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final AuthorityGrantService grants;
    private final WorkTaskService work;
    private final WorkTaskRepository tasks;
    private final ExecutionAttemptRepository attempts;

    private record Create(String requestId, String instruction, String acceptance) {}
    private record Connection(AuthorityBoundary.Principal agent, String instance) {}
    private record Receipt(String requestId, String digest, String taskId) {}
    public record View(String requestId, String taskId, String platformInstanceId, String ownerId, String agentId,
                       TaskState state, long version, String summary, String taskPath) {}

    public AgentTaskController(AuthorityRepository repo, AuthorityBoundary boundary, AuthorityGrantService grants, WorkTaskService work, WorkTaskRepository tasks,
                               ExecutionAttemptRepository attempts) {
        this.repo = repo;
        this.boundary = boundary;
        this.grants = grants;
        this.work = work;
        this.tasks = tasks;
        this.attempts = attempts;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public View create(HttpServletRequest request, @RequestBody String raw) {
        var connection = authenticate(request);
        var input = decode(raw);
        String digest = AuthorityRepository.hash(repo.encode(input));
        var previous = findReceipt(connection, input.requestId(), true);
        if (previous.isPresent()) {
            var receipt = previous.get();
            if (!digest.equals(receipt.digest())) throw new IllegalStateException("Original Task request changed");
            return view(connection, receipt);
        }

        var agent = connection.agent();
        var taskId = new TaskId("task-"+UUID.randomUUID());
        String actor = repo.actor(agent.owner());
        String instruction = input.instruction();
        if (input.acceptance() != null) instruction += "\n\nAcceptance criteria:\n"+input.acceptance();
        var command = new CreateWorkTaskCommand(taskId, TaskType.EXTERNAL_WORK, WorkTaskService.USER_TASK, actor,
                Set.of("general-work"), "general-work", instruction, TaskPriority.NORMAL, Set.of());
        var task = boundary.as(agent, () -> work.create(command));
        repo.jdbc().update("""
                INSERT INTO agent_task_receipt(instance_id, owner_id, agent_id, request_id, request_digest,
                                               task_id, created_ms)
                VALUES(?,?,?,?,?,?,?)
                """, connection.instance(), agent.owner(), agent.worker(), input.requestId(), digest, taskId.value(),
                System.currentTimeMillis());
        repo.auditAsSecretary(actor,agent.worker(),"TASK:"+taskId.value(),input.requestId(),"SECRETARY_TASK_CREATED","Task created");
        return view(connection, input.requestId(), task);
    }

    @GetMapping("/{taskId}")
    @Transactional
    public View read(HttpServletRequest request, @PathVariable String taskId) {
        var connection = authenticate(request);
        return view(connection, findReceipt(connection, taskId, false).orElseThrow());
    }

    @GetMapping("/by-request/{requestId}")
    @Transactional
    public View byRequest(HttpServletRequest request, @PathVariable String requestId) {
        var connection = authenticate(request);
        requireRequestId(requestId);
        return view(connection, findReceipt(connection, requestId, true).orElseThrow());
    }

    private Connection authenticate(HttpServletRequest request) {
        boundary.lock();
        if (!(request.getAttribute("authorityPrincipal") instanceof AuthorityBoundary.Principal agent)) {
            throw new SecurityException("Authenticated Agent required");
        }
        boundary.lockAgent(agent.worker());
        grants.enabledActor(agent);
        if (!boundary.processBoot(agent.worker(), request.getHeader("X-AIW-Agent-Boot"))) {
            throw new SecurityException("Current Agent process required");
        }
        return new Connection(agent, boundary.instance());
    }

    private static void requireRequestId(String value) {
        if(value==null || !UUID.fromString(value).toString().equals(value))
            throw new IllegalArgumentException("Canonical request UUID required");
    }

    private Create decode(String raw) {
        if (raw.getBytes(StandardCharsets.UTF_8).length > 65536) throw new IllegalArgumentException("Task request too large");
        var json = repo.decodeComplete(raw, JsonNode.class);
        if (json == null || !json.isObject() || json.properties().stream().anyMatch(e -> !CREATE_FIELDS.contains(e.getKey()))) {
            throw new IllegalArgumentException("Expected an ordinary text Task request");
        }
        String requestId = json.path("requestId").textValue();
        requireRequestId(requestId);
        String instruction = text(json.get("instruction"), 8000);
        if (instruction == null) throw new IllegalArgumentException("Task instruction required");
        return new Create(requestId, instruction, text(json.get("acceptance"), 2000));
    }

    private static String text(JsonNode value, int limit) {
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() || value.textValue().length() > limit) throw new IllegalArgumentException("Bounded text required");
        return value.textValue().isBlank() ? null : value.textValue().strip();
    }

    private Optional<Receipt> findReceipt(Connection connection, String id, boolean byRequest) {
        String field = byRequest ? "request_id" : "task_id";
        return repo.jdbc().query("""
                SELECT request_id, request_digest, task_id FROM agent_task_receipt
                 WHERE instance_id=? AND owner_id=? AND agent_id=? AND
                """+field+"=?", (rs, n) -> new Receipt(rs.getString(1), rs.getString(2), rs.getString(3)),
                connection.instance(), connection.agent().owner(), connection.agent().worker(), id).stream().findFirst();
    }

    private View view(Connection connection, Receipt receipt) {
        var task = tasks.find(new TaskId(receipt.taskId()))
                .filter(t -> WorkTaskService.USER_TASK.equals(t.subjectType())
                        && repo.actor(connection.agent().owner()).equals(t.subjectId())).orElseThrow();
        return view(connection, receipt.requestId(), task);
    }

    private View view(Connection connection, String requestId, WorkTask task) {
        String summary = task.state() == TaskState.COMPLETED
                ? attempts.findCompletionReport(task.id()).map(CompletionReport::summary).orElse(null) : null;
        String id = task.id().value();
        return new View(requestId, id, connection.instance(), connection.agent().owner(), connection.agent().worker(),
                task.state(), task.version(), summary, "/ui/tasks?task="+id);
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<?> denied() { return ResponseEntity.status(403).body(Map.of("code", "AGENT_TASK_DENIED")); }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("code", "AGENT_TASK_NOT_FOUND")); }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<?> invalid() { return ResponseEntity.unprocessableContent().body(Map.of("code", "AGENT_TASK_INVALID")); }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<?> conflict() { return ResponseEntity.status(409).body(Map.of("code", "AGENT_TASK_CONFLICT")); }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<?> unavailable() { return ResponseEntity.status(503).body(Map.of("code", "AGENT_TASK_UNCONFIRMED")); }
}
