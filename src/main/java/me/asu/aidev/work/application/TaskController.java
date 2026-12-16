package me.asu.aidev.work.application;

import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.execution.application.TaskHandoffs;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.work.port.TaskDependencyRepository;
import me.asu.aidev.work.port.WorkTaskRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;

@RestController
public class TaskController {
    public record Create(String requestId, String goalId, String instruction, String acceptance, Set<TaskId> dependsOn) {}
    public record Change(long version, String reason) {}
    public record Attempt(String id, int number, String worker, String state, Long startedAt, Long finishedAt,
                          String verdict, String summary, String failureCategory, String error, boolean stopRequested, boolean stopAcknowledged,
                          TaskHandoffs.Input handoff) {}
    public record Detail(WorkTask task, List<TaskId> dependsOn, List<Attempt> attempts) {}

    private final WebConsoleSecurityService security;
    private final GoalRepository goals;
    private final WorkTaskService work;
    private final WorkTaskRepository tasks;
    private final TaskDependencyRepository dependencies;
    private final TaskExecutionService execution;
    private final JdbcTemplate jdbc;

    public TaskController(WebConsoleSecurityService security, GoalRepository goals, WorkTaskService work,
                          WorkTaskRepository tasks, TaskDependencyRepository dependencies,
                          TaskExecutionService execution, JdbcTemplate jdbc) {
        this.security = security;
        this.goals = goals;
        this.work = work;
        this.tasks = tasks;
        this.dependencies = dependencies;
        this.execution = execution;
        this.jdbc = jdbc;
    }

    @GetMapping("/ui/direct-tasks")
    public ModelAndView page(HttpSession session) {
        operator(session);
        return new ModelAndView("ui/direct-tasks");
    }

    @GetMapping("/api/tasks")
    public List<WorkTask> list(@RequestParam(required = false) String goalId, HttpSession session) {
        String actor = operator(session);
        if (goalId == null) return tasks.findBySubject(WorkTaskService.USER_TASK, actor);
        goals.get(goalId, actor);
        return tasks.findBySubject(WorkTaskService.GOAL_TASK, goalId);
    }

    @PostMapping("/api/tasks")
    @Transactional
    public WorkTask create(@RequestBody Create input, HttpSession session) {
        String actor = operator(session);
        String goal = input.goalId();
        if (goal != null) {
            var draft = goals.get(goal, actor);
            goals.lock(draft);
            if (draft.deleted()) throw new IllegalStateException("Cannot add work to a deleted Goal");
        }
        var request = input.requestId() == null ? UUID.randomUUID() : UUID.fromString(input.requestId());
        var id = new TaskId("task-" + UUID.nameUUIDFromBytes((actor + "\n" + request).getBytes(StandardCharsets.UTF_8)));
        String subjectType = goal == null ? WorkTaskService.USER_TASK : WorkTaskService.GOAL_TASK;
        String subjectId = goal == null ? actor : goal;
        var predecessors = input.dependsOn() == null ? Set.<TaskId>of() : Set.copyOf(input.dependsOn());
        if (predecessors.size() > 32 || predecessors.contains(id)) throw new IllegalArgumentException("Invalid Task dependencies");
        for (var predecessor : predecessors) {
            // Creation only points to existing tasks. Dependencies cannot be edited afterwards.
            var earlier = owned(predecessor, actor);
            if (!subjectType.equals(earlier.subjectType()) || !subjectId.equals(earlier.subjectId()))
                throw new SecurityException("Task dependencies must belong to the same Goal or standalone owner");
        }
        String instruction = text(input.instruction(), 8000);
        if (input.acceptance() != null && !input.acceptance().isBlank())
            instruction += "\n\nAcceptance criteria:\n" + text(input.acceptance(), 2000);
        return work.createIfAbsent(new CreateWorkTaskCommand(id, TaskType.EXTERNAL_WORK, subjectType, subjectId,
                Set.of("general-work"), "general-work", instruction, TaskPriority.NORMAL, predecessors));
    }

    @GetMapping("/api/tasks/{id}")
    public Detail detail(@PathVariable String id, HttpSession session) {
        return view(owned(new TaskId(id), operator(session)));
    }

    @PostMapping("/api/tasks/{id}/cancel")
    @Transactional
    public Detail cancel(@PathVariable String id, @RequestBody Change input, HttpSession session) {
        String actor = operator(session);
        var task = lockOwned(new TaskId(id), actor, input.version());
        execution.cancelDirectTask(task.id(), actor, text(input.reason(), 2000));
        return view(work.get(task.id()));
    }

    @PostMapping("/api/tasks/{id}/retry")
    @Transactional
    public Detail retry(@PathVariable String id, @RequestBody Change input, HttpSession session) {
        String actor = operator(session);
        var task = lockOwned(new TaskId(id), actor, input.version());
        String reason = text(input.reason(), 2000);
        var history = view(task).attempts();
        if (task.state() != TaskState.FAILED || history.isEmpty() || !"FAILED".equals(history.getFirst().state()))
            throw new IllegalStateException("Only a reported failure can be retried; inspect any expired attempt first");
        Instant now = Instant.now();
        if (!tasks.retryFailed(task.id(), now)) throw new IllegalStateException("Task state changed");
        tasks.recordControlEvent(UUID.randomUUID().toString(), task.id(), history.getFirst().id(),
                "TASK_RETRY_REQUESTED", actor, reason, false, now);
        return view(work.get(task.id()));
    }

    private Detail view(WorkTask task) {
        var history = jdbc.query("""
                SELECT a.id,a.attempt_no,a.worker_id,a.state,a.started_at_epoch_ms,a.finished_at_epoch_ms,
                       a.completion_verdict,a.completion_summary,a.failure_category,a.termination_reason,
                       a.stop_requested_at_epoch_ms,a.stop_acknowledged_at_epoch_ms,h.location,h.manifest_path,h.sha256
                  FROM execution_attempt a LEFT JOIN execution_handoff h ON h.attempt_id=a.id AND h.task_id=a.task_id
                 WHERE a.task_id=? ORDER BY a.attempt_no DESC LIMIT 100
                """, (rs, i) -> new Attempt(rs.getString("id"), rs.getInt("attempt_no"), rs.getString("worker_id"),
                rs.getString("state"), epoch(rs, "started_at_epoch_ms"), epoch(rs, "finished_at_epoch_ms"), rs.getString("completion_verdict"),
                rs.getString("completion_summary"), rs.getString("failure_category"), rs.getString("termination_reason"),
                rs.getObject("stop_requested_at_epoch_ms") != null, rs.getObject("stop_acknowledged_at_epoch_ms") != null, rs.getString("sha256") == null ? null
                    : new TaskHandoffs.Input(rs.getString("location"), rs.getString("manifest_path"), rs.getString("sha256"))),
                task.id().value());
        return new Detail(task, dependencies.findDependencies(task.id()), history);
    }

    private static Long epoch(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private WorkTask lockOwned(TaskId id, String actor, long version) {
        owned(id, actor);
        if (!tasks.lock(id)) throw new NoSuchElementException("Task not found");
        var task = owned(id, actor);
        if (task.version() != version) throw new IllegalStateException("Task changed; reload before applying an action");
        return task;
    }

    private WorkTask owned(TaskId id, String actor) {
        var task = tasks.find(id).orElseThrow(() -> new NoSuchElementException("Task not found"));
        if (WorkTaskService.GOAL_TASK.equals(task.subjectType())) goals.get(task.subjectId(), actor);
        else if (!WorkTaskService.USER_TASK.equals(task.subjectType()) || !actor.equals(task.subjectId()))
            throw new NoSuchElementException("Task not found");
        return task;
    }

    private String operator(HttpSession session) {
        security.requireOperator(session);
        return security.actor(session);
    }

    private static String text(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max)
            throw new IllegalArgumentException("Required text exceeds its limit or is blank");
        return value.strip();
    }

    @ExceptionHandler({NoSuchElementException.class, SecurityException.class, IllegalArgumentException.class, IllegalStateException.class})
    public void invalid(RuntimeException error) {
        var status = switch (error) {
            case NoSuchElementException ignored -> HttpStatus.NOT_FOUND;
            case SecurityException ignored -> HttpStatus.FORBIDDEN;
            case IllegalArgumentException ignored -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.CONFLICT;
        };
        throw new ResponseStatusException(status, error.getMessage());
    }
}
