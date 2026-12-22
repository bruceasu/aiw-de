package me.asu.aidev.authority;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import me.asu.aidev.execution.guard.GuardContract;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.port.WorkTaskRepository;
import org.springframework.stereotype.Service;

/** Projects saved delegation receipts without starting or advancing an execution. */
@Service
public class TaskDelegationHistory {
    private static final String PROJECT = "agent-project";
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final WorkTaskRepository tasks;
    private final ExecutionAttemptRepository attempts;

    public TaskDelegationHistory(AuthorityRepository repo, AuthorityBoundary boundary, WorkTaskRepository tasks,
                                 ExecutionAttemptRepository attempts) {
        this.repo = repo;
        this.boundary = boundary;
        this.tasks = tasks;
        this.attempts = attempts;
    }

    public Map<String,Object> delegation(AuthorityBoundary.Principal agent, String request) {
        ActionPermissionContract.uuid(request);
        var run = saved(repo.actor(agent.owner()), key("secretary", agent.worker(), request)).orElseThrow();
        return view(agent, request, run);
    }

    public Map<String,Object> wish(AuthorityBoundary.Principal agent, String request) {
        ActionPermissionContract.uuid(request);
        var run = saved(repo.actor(agent.owner()), projectKey(agent.worker(), request)).or(() -> repo.jdbc().query("""
                SELECT e.run_json FROM selected_goal_proposal p JOIN goal_manager_turn t ON t.goal_id=p.goal_id
                  JOIN workflow_execution e ON e.id=t.execution_id JOIN authority_owner o ON o.id=p.owner_id AND o.actor=e.actor
                 WHERE p.owner_id=? AND p.worker_id=? AND p.request_id=? ORDER BY t.source_revision DESC LIMIT 1
                """, (rs,n) -> repo.decode(rs.getString(1), JsonNode.class), agent.owner(), agent.worker(), request)
                .stream().findFirst());
        if (run.isEmpty()) return Map.of();
        var status = view(agent, request, run.get());
        if ("COMPLETED".equals(status.get("state")) && status.get("taskId") instanceof String taskId) {
            repo.jdbc().query("""
                    SELECT d.delivery_json FROM execution_delivery d JOIN execution_attempt a ON a.id=d.attempt_id AND a.task_id=d.task_id
                     WHERE d.task_id=? AND a.state='COMPLETED' ORDER BY a.attempt_no DESC LIMIT 1
                    """, (rs,n) -> repo.decode(rs.getString(1), GuardContract.Delivery.class), taskId)
                    .stream().findFirst().ifPresent(delivery -> {
                        status.put("files", delivery.changes());
                        status.put("checksNotRun", delivery.checksNotRun());
                        status.put("checks", delivery.commandsRun().stream().map(raw -> {
                            var check = repo.decode(raw, Map.class);
                            var fields = new LinkedHashMap<String,Object>();
                            for (String field : List.of("commandId", "checkStatus", "exitCode"))
                                fields.put(field, check.get(field));
                            return fields;
                        }).toList());
                    });
        }
        return status;
    }

    public String secretaryExecutionForWish(String actor, String wish) {
        var keys = repo.jdbc().query("""
                SELECT p.worker_id,p.request_id FROM selected_goal_proposal p JOIN authority_owner o ON o.id=p.owner_id
                 WHERE p.goal_id=? AND o.actor=?
                """, (rs,n) -> projectKey(rs.getString(1), rs.getString(2)), wish, actor);
        if (keys.isEmpty()) return null;
        return saved(actor, keys.getFirst()).map(run -> run.path("id").textValue()).orElse(null);
    }

    private Optional<JsonNode> saved(String actor, String key) {
        return repo.jdbc().query("SELECT run_json FROM workflow_execution WHERE actor=? AND request_id=?",
                (rs,n) -> repo.decode(rs.getString(1), JsonNode.class), actor, key).stream().findFirst();
    }

    private Map<String,Object> view(AuthorityBoundary.Principal agent, String request, JsonNode run) {
        String id = run.path("id").textValue();
        if (id == null) throw new NoSuchElementException("Missing historical execution identifier");
        String reference = run.path("taskId").asText(run.path("completedTaskId").asText(""));
        var task = reference.isEmpty() ? Optional.<me.asu.aidev.work.domain.WorkTask>empty()
                : tasks.find(new TaskId(reference)).filter(value -> id.equals(value.subjectId()));
        String report = "", message = "";
        for (var event : run.path("events")) {
            message = event.path("content").asText();
            if ("RESULT".equals(event.path("type").asText())) report = message;
        }
        var status = new LinkedHashMap<String,Object>();
        status.put("requestId", request);
        status.put("ownerId", agent.owner());
        status.put("agentId", agent.worker());
        status.put("platformInstanceId", boundary.instance());
        status.put("planId", id);
        status.put("executionId", id);
        String state = run.path("state").asText();
        if ("RUNNING".equals(state) && task.filter(value -> switch (value.state()) {
            case FAILED, CANCELLED -> true;
            default -> false;
        }).isPresent()) state = "FAILED";
        status.put("state", state);
        status.put("version", run.path("version").asLong());
        status.put("taskId", task.map(value -> value.id().value()).orElse(null));
        status.put("taskState", task.map(value -> value.state().name()).orElse(null));
        status.put("activeLease", task.flatMap(value -> tasks.findLease(value.id())).isPresent());
        status.put("report", task.flatMap(value -> attempts.findCompletionReport(value.id())).map(CompletionReport::summary).orElse(report));
        status.put("message", message);
        status.put("executionPath", "/ui/tasks?execution="+id);
        return status;
    }

    private static String projectKey(String agent, String request) { return PROJECT+":"+key(PROJECT, agent, request); }

    private static String key(String purpose, String agent, String request) {
        return UUID.nameUUIDFromBytes((purpose+":"+agent+":"+request).getBytes(StandardCharsets.UTF_8)).toString();
    }
}
