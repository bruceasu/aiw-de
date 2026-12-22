package me.asu.aidev.work.application;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.execution.guard.GuardContract;
import me.asu.aidev.execution.guard.ExecutionGuard;
import me.asu.aidev.execution.guard.TaskChecks;
import me.asu.aidev.execution.run.ExecutionRuns;
import me.asu.aidev.execution.tools.SharedToolAccess;
import me.asu.aidev.execution.skills.SkillFileContract;
import me.asu.aidev.worker.application.TeamMembers;
import me.asu.aidev.execution.application.TaskHandoffs;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.issues.Issues;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.work.port.TaskDependencyRepository;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.execution.application.ExecutionLocations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.view.RedirectView;

@RestController
public class TaskController {
    public record Create(String requestId, String goalId, String instruction, String acceptance,
                         Set<TaskId> dependsOn, String memberId, Boolean workspace,
                         List<GuardContract.Command> requiredChecks, GuardContract.Budget budget,
                         List<SharedToolAccess.Ref> sharedTools, String issueId, String workingDirectory,
                         TaskChecks.ApprovalMode commandApprovalMode) {
        public Create {
            workspace = Boolean.TRUE.equals(workspace);
            requiredChecks = requiredChecks == null ? List.of() : List.copyOf(requiredChecks);
            commandApprovalMode = commandApprovalMode == null ? TaskChecks.ApprovalMode.ALWAYS : commandApprovalMode;
            sharedTools = sharedTools == null ? List.of() : List.copyOf(sharedTools);
            workingDirectory = workingDirectory == null || workingDirectory.isBlank() ? null : workingDirectory.strip();
            if (sharedTools.size() > 8 || sharedTools.stream().map(SharedToolAccess.Ref::id).distinct().count() != sharedTools.size())
                throw new IllegalArgumentException("Choose up to eight distinct shared tools");
        }
        public Create(String requestId, String goalId, String instruction, String acceptance,
                      Set<TaskId> dependsOn, String memberId, Boolean workspace,
                      List<GuardContract.Command> requiredChecks, GuardContract.Budget budget,
                      List<SharedToolAccess.Ref> sharedTools) {
            this(requestId, goalId, instruction, acceptance, dependsOn, memberId, workspace, requiredChecks, budget, sharedTools, null, null, null);
        }
        public Create(String requestId, String goalId, String instruction, String acceptance,
                      Set<TaskId> dependsOn, String memberId, boolean workspace) {
            this(requestId, goalId, instruction, acceptance, dependsOn, memberId, workspace, List.of(), null, List.of());
        }
        public Create(String requestId, String goalId, String instruction, String acceptance, Set<TaskId> dependsOn) {
            this(requestId, goalId, instruction, acceptance, dependsOn, null, false);
        }
        public Create(String requestId, String goalId, String instruction, String acceptance,
                      Set<TaskId> dependsOn, String memberId) {
            this(requestId, goalId, instruction, acceptance, dependsOn, memberId, false);
        }
    }
    public record Change(long version, String reason) {}
    public record Retry(long version, String reason, String instruction) {}
    public record Correction(long version, String reason, Create task) {}
    public record Attempt(String id, int number, String worker, String state, Long startedAt, Long finishedAt,
                          String verdict, String summary, String failureCategory, String error, boolean stopRequested, boolean stopAcknowledged,
                          TaskHandoffs.Input handoff, GuardContract.Delivery delivery, List<TaskChecks.CheckResult> checks) {
        Attempt withChecks(List<TaskChecks.CheckResult> receipts) {
            return new Attempt(id, number, worker, state, startedAt, finishedAt, verdict, summary,
                    failureCategory, error, stopRequested, stopAcknowledged, handoff, delivery, receipts);
        }
    }
    public record Role(String id, long revision, String name) {}
    public record Acceptance(String verdict, String reason) {}
    public record Progress(String phase, boolean interrupted, Long heartbeatAt, long leaseExpiresAt,
                           Long lastProgressAt, Long operationStartedAt, String attemptId) {}
    public record ConsoleTasks(List<WorkTask> tasks, Map<String,Progress> progress) {}
    public record Detail(WorkTask task, List<TaskId> dependsOn, List<Attempt> attempts, Role role, String successorTaskId,
                         List<SharedToolAccess.Ref> sharedTools, List<Map<String,Object>> budgets, String editableInstruction,
                         Acceptance managerAcceptance, String correctionTaskId, Progress progress, String workingDirectory) {}

    private static final String WORKSPACE_INSTRUCTION = "\n\nExecution limits: Use only the assigned task directory. ";
    private static final int TASK_CONTENT_LIMIT = 64 * 1024;

    private final WebConsoleSecurityService security;
    private final GoalRepository goals;
    private final WorkTaskService work;
    private final WorkTaskRepository tasks;
    private final TaskDependencyRepository dependencies;
    private final TaskExecutionService execution;
    private final JdbcTemplate jdbc;
    private final AuthorityBoundary authority;
    private final TeamMembers members;
    private final TaskWorkspace workspace;
    private final ExecutionLocations locations;
    private final ExecutionRuns runs;
    private final ExecutionGuard guard;
    private final SharedToolAccess sharedTools;
    private final Issues issues;
    private final ManagerProfileSelection manager;
    private final TransactionTemplate transactions;

    public TaskController(WebConsoleSecurityService security, GoalRepository goals, WorkTaskService work,
                          WorkTaskRepository tasks, TaskDependencyRepository dependencies,
                          TaskExecutionService execution, JdbcTemplate jdbc, AuthorityBoundary authority, TeamMembers members,
                          TaskWorkspace workspace, ExecutionGuard guard, SharedToolAccess sharedTools, Issues issues,
                          ManagerProfileSelection manager, TransactionTemplate transactions, ExecutionLocations locations,
                          ExecutionRuns runs) {
        this.security = security;
        this.goals = goals;
        this.work = work;
        this.tasks = tasks;
        this.dependencies = dependencies;
        this.execution = execution;
        this.jdbc = jdbc;
        this.authority = authority;
        this.members = members;
        this.workspace = workspace;
        this.locations = locations;
        this.runs = runs;
        this.guard = guard;
        this.sharedTools = sharedTools;
        this.issues = issues;
        this.manager = manager;
        this.transactions = transactions;
    }

    @GetMapping("/ui/tasks")
    public ModelAndView page(@RequestParam(required = false) String member, HttpSession session, HttpServletRequest request) {
        String actor = operator(session);
        var roles = members.activeRoles(actor);
        boolean unavailable = member != null && roles.stream().noneMatch(role -> member.equals(role.get("id")));
        var model = new ModelAndView("ui/tasks");
        model.addObject("taskRoles", roles);
        model.addObject("selectedTaskRole", member);
        model.addObject("taskRoleUnavailable", unavailable);
        boolean admin = security.role(session).canAdmin();
        model.addObject("taskWorkspaceEnabled", admin);
        model.addObject("localTaskDirectory", admin && security.localRequest(request));
        model.addObject("canOpenTaskDirectory", admin && security.localRequest(request) && System.getenv("SystemRoot") != null);
        model.addObject("taskBudgetRequired", workspace.budgetRequired());
        model.addObject("taskSharedTools", admin ? sharedTools.executable() : List.of());
        return model;
    }

    @GetMapping("/ui/direct-tasks")
    public RedirectView previousTaskLink() {
        var redirect=new RedirectView("/ui/tasks",true);
        redirect.setPropagateQueryParams(true);
        return redirect;
    }

    @GetMapping("/ui/tasks/new")
    public RedirectView newTask() {
        return new RedirectView("/ui/tasks#task-create",true);
    }

    @GetMapping("/ui/tasks/{id}")
    public ModelAndView taskPage(@PathVariable String id,HttpSession session) {
        return new ModelAndView("redirect:/ui/tasks",Map.of("task",owned(new TaskId(id),operator(session)).id().value()));
    }

    @GetMapping("/api/tasks")
    public List<WorkTask> list(@RequestParam(required = false) String goalId,
                               @RequestParam(required = false) String execution, HttpSession session) {
        String actor = operator(session);
        if (goalId != null && execution != null) throw new IllegalArgumentException("Choose a Goal or an execution.");
        if (goalId == null) return tasks.findVisible(actor,execution);
        goals.get(goalId, actor);
        return tasks.findBySubject(WorkTaskService.GOAL_TASK, goalId);
    }

    @GetMapping(value = "/api/tasks", params = "view=console")
    public ConsoleTasks consoleTasks(@RequestParam(required = false) String goalId,
                                     @RequestParam(required = false) String execution, HttpSession session) {
        var visible = list(goalId, execution, session);
        return new ConsoleTasks(visible, progress(visible));
    }

    @PostMapping("/api/tasks")
    @Transactional
    public WorkTask create(@RequestBody Create input, HttpSession session) {
        String actor = operator(session);
        if (input.workspace() || !input.sharedTools().isEmpty()) security.requireAdmin(session);
        if (!input.workspace() && (!input.requiredChecks().isEmpty() || input.budget() != null || input.workingDirectory() != null))
            throw new IllegalArgumentException("Required checks, budgets and a working directory need a writable workspace task");
        String directory = null;
        if (input.workingDirectory() != null) {
            if (!security.localOnly()) throw new SecurityException("指定工作目录仅限本机管理控制台");
            directory = locations.localDirectory(input.workingDirectory());
        }
        if (!input.workspace() && !input.sharedTools().isEmpty() && workspace.budgetRequired())
            throw new IllegalArgumentException("Shared tools need a budgeted workspace task in enforced accounting mode");
        // Serialize assignment with member edits and retirement.
        authority.lock();
        if (input.issueId() != null) issues.find(actor, input.issueId());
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
            if (input.workspace() && owned(me.asu.aidev.execution.guard.TaskLineage.current(jdbc, predecessor), actor).state() != TaskState.COMPLETED)
                throw new IllegalStateException("Workspace tasks require completed dependencies to freeze their results");
        }
        var existing = tasks.find(id);
        var automaticCommands = input.commandApprovalMode().automaticCommands(input.requiredChecks());
        TeamMembers.Profile member = null;
        if (existing.isPresent()) {
            var previousLocation = locations.taskLocation(existing.get());
            if (!Objects.equals(directory, previousLocation == null || previousLocation.temporary() ? null : previousLocation.location()))
                throw new IllegalStateException("This request already has a different working directory");
            member = members.directAssignment(id.value());
            if (!Objects.equals(input.memberId(), member == null ? null : member.id()))
                throw new IllegalStateException("This request already has a different employee role");
            if (input.workspace() && TaskWorkspace.enabled(existing.get()))
                workspace.checkReplay(existing.get(), input.requiredChecks(), input.budget(), automaticCommands);
            if (!Set.copyOf(input.sharedTools()).equals(Set.copyOf(sharedTools.originalBindings(id.value()))))
                throw new IllegalStateException("This request already has different shared tools");
        } else if (input.memberId() != null) {
            member = members.forRun(actor, input.memberId(), List.of());
            if (!member.settings().allowedProfiles().isEmpty())
                throw new IllegalArgumentException("This role restricts model profiles and cannot run as an ordinary task");
        }

        String instruction = taskContent(input.instruction(), input.acceptance());
        String skill = input.workspace() ? "workspace-work" : "general-work";
        var capabilities = new HashSet<>(Set.of(skill));
        if (!input.sharedTools().isEmpty()) capabilities.add(SharedToolAccess.CAPABILITY);
        if (input.workspace()) {
            capabilities.addAll(workspace.capabilities(input.requiredChecks(), automaticCommands));
            instruction += WORKSPACE_INSTRUCTION
                    + "Use the host file tools to inspect and update the directory and save the requested files there. "
                    + "Read, search and write are authorized. Git operations and formal questions are unavailable. "
                    + "If an essential input is missing, report it as a blocker in the result.";
            if (input.requiredChecks().isEmpty()) instruction += " Commands are unavailable.";
            else instruction += "\nRun each fixed required command after changing files. Pause if the host requests owner approval. Command IDs: "
                    + String.join(", ", input.requiredChecks().stream().map(GuardContract.Command::id).toList());
        }
        if (member != null) {
            instruction += members.context(member);
            if (member.settings().acceptance() != null)
                instruction += "\nRole acceptance criteria:\n" + member.settings().acceptance();
            capabilities.addAll(member.settings().requiredCapabilities());
            capabilities.add(SkillFileContract.CAPABILITY);
            if (!members.materials(member, List.of()).isEmpty()) capabilities.add("task-materials-v1");
        }
        if (input.workspace() && existing.isEmpty()) workspace.authorize(id, actor, input.requiredChecks(), input.budget(), automaticCommands);
        var created = work.createIfAbsent(new CreateWorkTaskCommand(id, TaskType.EXTERNAL_WORK, subjectType, subjectId,
                Set.copyOf(capabilities), skill, instruction, input.workspace() ? "workspace" : null,
                null, TaskPriority.NORMAL, predecessors));
        if (existing.isEmpty()) {
            if (directory != null) locations.allocate("task:" + id.value(), directory);
            if (member != null) members.assignDirect(id.value(), actor, member);
            sharedTools.bind(id.value(), input.sharedTools());
            if (input.workspace()) workspace.freeze(id, member);
        }
        if (input.issueId() != null) issues.link(actor, input.issueId(), created.id());
        return created;
    }

    @GetMapping("/api/tasks/{id}")
    public Detail detail(@PathVariable String id, HttpSession session) {
        return view(owned(new TaskId(id), operator(session)));
    }

    @GetMapping("/api/tasks/{id}/attempts/{attempt}/events")
    public List<Map<String,Object>> attemptEvents(@PathVariable String id, @PathVariable String attempt, HttpSession session) {
        String actor = operator(session);
        owned(new TaskId(id), actor);
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM execution_attempt WHERE task_id=? AND id=?)",
                Boolean.class, id, attempt))) throw new NoSuchElementException("Attempt not found");
        return runs.taskTimeline(id, attempt, actor);
    }

    @PostMapping("/api/tasks/{id}/open-working-directory")
    public Map<String,Boolean> openWorkingDirectory(@PathVariable String id, HttpSession session, HttpServletRequest request) {
        security.requireAdmin(session);
        String windows = System.getenv("SystemRoot");
        if (!security.localRequest(request) || windows == null)
            throw new SecurityException("仅可在本机 Windows 控制台打开工作目录");
        var task = owned(new TaskId(id), operator(session));
        var location = WorkTaskService.direct(task) ? locations.taskLocation(task) : null;
        if (location == null || location.cleaned()) throw new IllegalStateException("工作目录尚未分配或已释放");
        String directory = locations.localDirectory(location.location());
        if (!Path.of(directory).equals(Path.of(location.location())))
            throw new IllegalStateException("工作目录位置已变更");
        try {
            new ProcessBuilder(Path.of(windows, "explorer.exe").toString(), directory).start();
        } catch (IOException error) {
            throw new IllegalStateException("无法打开 Windows 文件资源管理器", error);
        }
        return Map.of("opened", true);
    }

    @PostMapping("/api/tasks/{id}/manager-acceptance")
    public Detail acceptDelivery(@PathVariable String id, @RequestBody Change input, HttpSession session) {
        String actor = operator(session);
        var task = owned(new TaskId(id), actor);
        var detail = view(task);
        if (task.version() != input.version() || !WorkTaskService.direct(task) || task.state() != TaskState.COMPLETED
                || detail.attempts().isEmpty() || !"COMPLETED".equals(detail.attempts().getFirst().state()))
            throw new IllegalStateException("A completed current delivery is required");
        if (detail.managerAcceptance() != null) return detail;
        var attempt = detail.attempts().getFirst();
        var outcome = manager.acceptTask(actor, id, Map.of(
                "instruction", task.instruction(),
                "workerReport", Objects.toString(attempt.summary(), ""),
                "verifiedChecks", attempt.checks().toString(),
                "recordedDelivery", Objects.toString(attempt.delivery(), ""),
                "handoffReference", Objects.toString(attempt.handoff(), "")));
        return transactions.execute(status -> {
            authority.lock();
            var current = lockOwned(task.id(), actor, input.version());
            var latest = view(current);
            if (latest.managerAcceptance() == null)
                tasks.recordControlEvent(outcome.requestId(), task.id(), attempt.id(), "MANAGER_" + outcome.kind(),
                        actor, outcome.advice(), false, Instant.now());
            return view(current);
        });
    }

    @PostMapping("/api/tasks/{id}/corrections")
    @Transactional
    public WorkTask correctDelivery(@PathVariable String id, @RequestBody Correction input, HttpSession session) {
        String actor = operator(session);
        authority.lock();
        var original = lockOwned(new TaskId(id), actor, input.version());
        var detail = view(original);
        var acceptance = detail.managerAcceptance();
        if (original.state() != TaskState.COMPLETED || acceptance == null || !"CHANGES_REQUIRED".equals(acceptance.verdict()))
            throw new IllegalStateException("A delivery rejected by the manager is required");
        var request = input.task();
        if (request == null || request.requestId() == null || !Objects.equals(request.goalId(),
                WorkTaskService.GOAL_TASK.equals(original.subjectType()) ? original.subjectId() : null))
            throw new IllegalArgumentException("The correction requires a request ID and the original task's scope");
        var requestedId = new TaskId("task-" + UUID.nameUUIDFromBytes(
                (actor + "\n" + UUID.fromString(request.requestId())).getBytes(StandardCharsets.UTF_8)));
        if (detail.correctionTaskId() != null && !detail.correctionTaskId().equals(requestedId.value()))
            throw new IllegalStateException("A linked correction already exists for this delivery");
        String reason = text(input.reason(), 2000);
        var correction = create(request, session);
        if (correction.id().equals(original.id())) throw new IllegalArgumentException("A correction needs a new request ID");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM work_task_correction WHERE completed_task_id=? AND correction_task_id=?",
                Integer.class, id, correction.id().value()) == 0) {
            tasks.linkCorrection(original.id(), correction.id(), actor, reason, Instant.now());
        }
        return correction;
    }

    @PostMapping("/api/tasks/{id}/cancel")
    @Transactional
    public Detail cancel(@PathVariable String id, @RequestBody Change input, HttpSession session) {
        String actor = operator(session);
        authority.lock();
        var task = lockOwned(new TaskId(id), actor, input.version());
        execution.cancelDirectTask(task.id(), actor, text(input.reason(), 2000));
        return view(work.get(task.id()));
    }

    @PostMapping("/api/tasks/{id}/retry")
    @Transactional
    public Detail retry(@PathVariable String id, @RequestBody Retry input, HttpSession session) {
        String actor = operator(session);
        authority.lock();
        var task = lockOwned(new TaskId(id), actor, input.version());
        String reason = text(input.reason(), 2000);
        var member = members.directAssignment(task.id().value());
        if (member != null && "ARCHIVED".equals(members.get(actor, member.id()).state()))
            throw new IllegalStateException("This role was dissolved. Create a new task with an active role");
        var detail = view(task);
        var history = detail.attempts();
        boolean reopen = task.state() == TaskState.COMPLETED && detail.managerAcceptance() != null
                && "CHANGES_REQUIRED".equals(detail.managerAcceptance().verdict());
        if (reopen && detail.correctionTaskId() != null)
            throw new IllegalStateException("A linked correction already exists for this delivery");
        if (reopen && !dependencies.findDependents(task.id()).isEmpty())
            throw new IllegalStateException("This delivery already has dependent tasks. Create a linked correction instead.");
        if (!reopen && (task.state() != TaskState.FAILED || history.isEmpty() || !"FAILED".equals(history.getFirst().state())))
            throw new IllegalStateException("Only a reported failure can be retried; inspect any expired attempt first");
        Instant now = Instant.now();
        if (TaskWorkspace.enabled(task)) workspace.checkRetry(task.id());
        if (task.requiredCapabilities().contains(SharedToolAccess.CAPABILITY)) sharedTools.requireSettled(id);
        if (input.instruction() != null) {
            String updated = taskContent(input.instruction(), null);
            if (!updated.equals(editableInstruction(task, member))) {
                String instruction = updated + fixedInstruction(task, member);
                if (!tasks.reviseInstruction(task.id(), task.state(), task.version(), task.instructionRevision(),
                        instruction, actor, reason, now)) throw new IllegalStateException("Task changed; reload before retrying");
            }
        }
        boolean queued = reopen ? tasks.transitionState(task.id(), TaskState.COMPLETED, TaskState.READY, now)
                : tasks.retryFailed(task.id(), now);
        if (!queued) throw new IllegalStateException("Task state changed");
        tasks.recordControlEvent(UUID.randomUUID().toString(), task.id(), history.getFirst().id(),
                "TASK_RETRY_REQUESTED", actor, reason, false, now);
        return view(work.get(task.id()));
    }

    private Detail view(WorkTask task) {
        var requiredChecks = WorkTaskService.direct(task) ? guard.requiredTaskChecks(task) : List.<String>of();
        var history = jdbc.query("""
                SELECT a.id,a.attempt_no,a.worker_id,a.state,a.started_at_epoch_ms,a.finished_at_epoch_ms,
                       a.completion_verdict,a.completion_summary,a.failure_category,a.termination_reason,
                       a.stop_requested_at_epoch_ms,a.stop_acknowledged_at_epoch_ms,h.location,h.manifest_path,h.sha256,d.delivery_json
                  FROM execution_attempt a LEFT JOIN execution_handoff h ON h.attempt_id=a.id AND h.task_id=a.task_id
                  LEFT JOIN execution_delivery d ON d.attempt_id=a.id AND d.task_id=a.task_id
                 WHERE a.task_id=? ORDER BY a.attempt_no DESC LIMIT 100
                """, (rs, i) -> new Attempt(rs.getString("id"), rs.getInt("attempt_no"), rs.getString("worker_id"),
                rs.getString("state"), epoch(rs, "started_at_epoch_ms"), epoch(rs, "finished_at_epoch_ms"), rs.getString("completion_verdict"),
                rs.getString("completion_summary"), rs.getString("failure_category"), rs.getString("termination_reason"),
                rs.getObject("stop_requested_at_epoch_ms") != null, rs.getObject("stop_acknowledged_at_epoch_ms") != null, rs.getString("sha256") == null ? null
                    : new TaskHandoffs.Input(rs.getString("location"), rs.getString("manifest_path"), rs.getString("sha256")),
                workspace.delivery(rs.getString("delivery_json")), List.of()),
                task.id().value());
        if (!requiredChecks.isEmpty())
            history = history.stream().map(attempt -> attempt.withChecks(
                    TaskChecks.readTask(jdbc, task.id().value(), attempt.id(), requiredChecks))).toList();
        var member = WorkTaskService.direct(task) ? members.directAssignment(task.id().value()) : null;
        Role role = member == null ? null : new Role(member.id(), member.revision(), member.name());
        String successor = WorkTaskService.direct(task) && task.state() == TaskState.CONTINUED
                ? guard.taskSuccessor(task.id()) : null;
        var grants = task.requiredCapabilities().contains(SharedToolAccess.CAPABILITY)
                ? sharedTools.bindings(task.id().value()) : List.<SharedToolAccess.Ref>of();
        var budgets = TaskWorkspace.enabled(task) ? guard.context(task.id().value()).budgets() : List.<Map<String,Object>>of();
        var acceptance = WorkTaskService.direct(task) && !history.isEmpty() ? jdbc.query("""
                SELECT action,reason FROM work_task_control_event
                 WHERE task_id=? AND attempt_id=? AND action IN (
                    'MANAGER_ACCEPTED','MANAGER_CHANGES_REQUIRED','MANAGER_INSUFFICIENT_EVIDENCE')
                 ORDER BY created_at_epoch_ms DESC LIMIT 1
                """, (rs, i) -> new Acceptance(rs.getString("action").substring("MANAGER_".length()),
                rs.getString("reason")), task.id().value(), history.getFirst().id()).stream().findFirst().orElse(null) : null;
        String editable = WorkTaskService.direct(task) && (task.state() == TaskState.FAILED
                || task.state() == TaskState.COMPLETED && acceptance != null && "CHANGES_REQUIRED".equals(acceptance.verdict()))
                ? editableInstruction(task, member) : null;
        String correction = acceptance == null ? null : jdbc.queryForList("""
                SELECT correction_task_id FROM work_task_correction WHERE completed_task_id=?
                 ORDER BY created_at_epoch_ms DESC, correction_task_id DESC LIMIT 1
                """, String.class, task.id().value()).stream().findFirst().orElse(null);
        var location = WorkTaskService.direct(task) ? locations.taskLocation(task) : null;
        return new Detail(task, dependencies.findDependencies(task.id()), history, role, successor, grants, budgets,
                editable, acceptance, correction, progress(List.of(task)).get(task.id().value()),
                location == null || location.cleaned() ? null : location.location());
    }

    private Map<String,Progress> progress(List<WorkTask> visible) {
        var active = visible.stream().filter(task -> Set.of(TaskState.CLAIMED, TaskState.RUNNING, TaskState.YIELDING)
                        .contains(task.state())).map(task -> task.id().value()).toList();
        var progress = new HashMap<String,Progress>();
        long now = System.currentTimeMillis();
        for (int start = 0; start < active.size(); start += 250) {
            var batch = active.subList(start, Math.min(start + 250, active.size()));
            String placeholders = String.join(",", Collections.nCopies(batch.size(), "?"));
            jdbc.query("""
                    SELECT t.id,t.state,t.lease_heartbeat_at_epoch_ms,t.lease_expires_at_epoch_ms,
                           a.id AS attempt_id,a.started_at_epoch_ms,a.stop_requested_at_epoch_ms,
                           o.tool_id,o.started_ms AS operation_started, e.event_type,e.occurred_ms,
                           (SELECT MAX(done.finished_ms) FROM execution_operation done WHERE done.task_id=t.id
                               AND done.attempt_id=a.id AND done.state IN ('SUCCEEDED','FAILED','REJECTED')) AS operation_result,
                           (SELECT MAX(done.occurred_ms) FROM execution_run_event done WHERE done.attempt_id=a.id
                               AND done.event_type IN ('model-terminal','guard-finished','validation-passed','delivery-pending')) AS event_result
                      FROM work_task t
                      JOIN execution_attempt a ON a.task_id=t.id AND a.lease_token=t.lease_token
                      LEFT JOIN execution_operation o ON o.operation_id=(
                           SELECT current_op.operation_id FROM execution_operation current_op WHERE current_op.task_id=t.id
                               AND current_op.attempt_id=a.id AND current_op.state='STARTED'
                               ORDER BY current_op.started_ms DESC,current_op.operation_id DESC LIMIT 1)
                      LEFT JOIN execution_run_event e ON e.attempt_id=a.id AND e.sequence_no=(
                           SELECT MAX(ev.sequence_no) FROM execution_run_event ev WHERE ev.attempt_id=a.id
                               AND ev.event_type IN ('model-request','model-terminal','native-turn-started',
                                   'guard-start','guard-finished','validation-passed','delivery-pending'))
                     WHERE t.lease_expires_at_epoch_ms IS NOT NULL
                       AND t.state IN ('CLAIMED','RUNNING','YIELDING') AND t.id IN (%s)
                    """.formatted(placeholders), row -> {
                long expiry = row.getLong("lease_expires_at_epoch_ms");
                boolean interrupted = expiry <= now;
                String tool = row.getString("tool_id");
                String event = Objects.toString(row.getString("event_type"), "");
                String phase = interrupted ? "INTERRUPTED" : row.getObject("stop_requested_at_epoch_ms") != null ? "STOPPING"
                        : tool != null ? ("MODEL".equals(tool) ? "MODEL" : "TOOL")
                        : switch (event) {
                            case "model-request", "native-turn-started" -> "MODEL";
                            case "delivery-pending" -> "DELIVERING";
                            default -> row.getString("state");
                        };
                Long operationStarted = epoch(row, "operation_started");
                if (operationStarted == null && "MODEL".equals(phase)) operationStarted = epoch(row, "occurred_ms");
                Long last = null;
                for (String column : List.of("started_at_epoch_ms", "operation_result", "event_result")) {
                    Long time = epoch(row, column);
                    if (time != null && (last == null || time > last)) last = time;
                }
                progress.put(row.getString("id"), new Progress(phase, interrupted, epoch(row, "lease_heartbeat_at_epoch_ms"),
                        expiry, last, operationStarted, row.getString("attempt_id")));
            }, batch.toArray());
        }
        return progress;
    }

    private String editableInstruction(WorkTask task, TeamMembers.Profile member) {
        String fixed = fixedInstruction(task, member);
        return fixed.isEmpty() ? task.instruction() : task.instruction().replace(fixed, "").strip();
    }

    private String fixedInstruction(WorkTask task, TeamMembers.Profile member) {
        if (!TaskWorkspace.enabled(task) && member == null) return "";
        var revisions = tasks.instructionRevisions(task.id());
        if (revisions.isEmpty()) return "";
        String original = revisions.getFirst().instruction();
        int start = TaskWorkspace.enabled(task) ? original.lastIndexOf(WORKSPACE_INSTRUCTION) : -1;
        if (start < 0 && member != null) start = original.lastIndexOf(members.context(member).stripTrailing());
        return start < 0 ? "" : original.substring(start);
    }
    private static Long epoch(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private WorkTask lockOwned(TaskId id, String actor, long version) {
        if (!WorkTaskService.direct(owned(id, actor))) throw new IllegalStateException("Use the existing Plan controls for this task");
        if (!tasks.lock(id)) throw new NoSuchElementException("Task not found");
        var task = owned(id, actor);
        if (task.version() != version) throw new IllegalStateException("Task changed; reload before applying an action");
        return task;
    }

    private WorkTask owned(TaskId id, String actor) {
        if (!tasks.visible(id,actor)) throw new NoSuchElementException("Task not found");
        return tasks.find(id).orElseThrow(() -> new NoSuchElementException("Task not found"));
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

    static String taskContent(String instruction, String acceptance) {
        if (instruction == null || instruction.isBlank())
            throw new IllegalArgumentException("Task instruction is required");
        String content = instruction.strip();
        if (acceptance != null && !acceptance.isBlank()) content += "\n\nAcceptance criteria:\n" + acceptance.strip();
        if (content.length() > TASK_CONTENT_LIMIT || content.getBytes(StandardCharsets.UTF_8).length > TASK_CONTENT_LIMIT)
            throw new IllegalArgumentException("任务说明和验收条件合计最多 64 KB（UTF-8）。");
        return content;
    }

    @ExceptionHandler({NoSuchElementException.class, SecurityException.class, IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<Map<String,String>> invalid(RuntimeException error) {
        var status = switch (error) {
            case NoSuchElementException ignored -> HttpStatus.NOT_FOUND;
            case SecurityException ignored -> HttpStatus.FORBIDDEN;
            case IllegalArgumentException ignored -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.CONFLICT;
        };
        String message = error.getMessage() == null ? status.getReasonPhrase() : error.getMessage();
        return ResponseEntity.status(status).body(Map.of("error",message));
    }
}
