package me.asu.aidev.workflow.protocol.http;

import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.List;
import me.asu.aidev.goal.application.GoalImages.Image;
import me.asu.aidev.fleet.application.FleetDashboardService;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.workspace.application.ManagedWorkspaceService;
import me.asu.aidev.workflow.application.WorkflowEditorService;
import me.asu.aidev.workflow.application.WorkflowPlanService;
import me.asu.aidev.workflow.application.WorkflowCancellationService;
import me.asu.aidev.workflow.application.WorkflowPlanArchiveService;
import me.asu.aidev.workflow.domain.WorkflowPlan;
import me.asu.aidev.workflow.domain.WorkflowPlanSpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class WorkflowEditorController {
    @org.springframework.beans.factory.annotation.Autowired
    private me.asu.aidev.workflow.application.WorkflowGitDeliveryService gitDelivery;
    @Value("${aidev.worker.attempt-warning-ms:${AIW_WORKER_ATTEMPT_TIMEOUT_MS:${AIW_AGENT_TASK_TIMEOUT_MS:900000}}}")
    private long attemptWarningMs = 900000;
    private final WorkflowEditorService editor;
    private final WorkflowPlanService plans;
    private final WorkflowCancellationService cancellation;
    private final WorkflowPlanArchiveService archives;
    private final FleetDashboardService fleet;
    private final WebConsoleSecurityService security;
    private final ManagedWorkspaceService workspaces;
    private final me.asu.aidev.workflow.application.WorkflowRepairAuthorizationService repairs;
    private me.asu.aidev.workflow.jdbc.JdbcConfiguredPlanHistoryRepository configuredHistory;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.workflow.application.FactoryPlanLifecycle> factoryPlans;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.workflow.application.WorkflowRuns> workflowRuns;
    @org.springframework.beans.factory.annotation.Autowired
    private me.asu.aidev.execution.run.ExecutionRuns executionRuns;

    @org.springframework.beans.factory.annotation.Autowired
    public void setConfiguredHistory(me.asu.aidev.workflow.jdbc.JdbcConfiguredPlanHistoryRepository history) {
        this.configuredHistory = history;
    }

    public WorkflowEditorController(WorkflowEditorService editor, WorkflowPlanService plans,
                                    WorkflowCancellationService cancellation,
                                    WorkflowPlanArchiveService archives,
                                    FleetDashboardService fleet,
                                    WebConsoleSecurityService security, ManagedWorkspaceService workspaces,
                                    me.asu.aidev.workflow.application.WorkflowRepairAuthorizationService repairs) {
        this.editor = editor;
        this.plans = plans;
        this.cancellation = cancellation;
        this.archives = archives;
        this.fleet = fleet;
        this.security = security;
        this.workspaces = workspaces;
        this.repairs = repairs;
    }

    @GetMapping("/ui/plans")
    public String listPage(@RequestParam(defaultValue = "current") String view, Model model) {
        model.addAttribute("page", "plans");
        boolean archived = "archived".equals(view);
        model.addAttribute("archivedView", archived);
        var rows = plans.list(archived);
        model.addAttribute("plans", rows);
        var executionStates = new java.util.HashMap<String, String>();
        if (configuredHistory != null) for (WorkflowPlan plan : rows) {
            var state = configuredHistory.stateForList(plan.id());
            if (state != null && (plans.steps(plan.id()).isEmpty() || factoryPlans.getObject().view(plan.id())!=null)) executionStates.put(plan.id(),
                    me.asu.aidev.workflow.jdbc.JdbcConfiguredPlanHistoryRepository.displayState(state));
        }
        for (WorkflowPlan plan : rows) {
            var review=factoryPlans.getObject().view(plan.id())==null ? null : factoryPlans.getObject().review(plan.id());
            if (review!=null && !"PASSED".equals(review.state()) && "COMPLETED".equals(executionStates.get(plan.id())))
                executionStates.put(plan.id(),"CHANGES_REQUIRED".equals(review.state())?"NEEDS_ATTENTION":"AWAITING_REVIEW");
            var delivery=gitDelivery.view(plan.id());
            if (!java.util.Set.of("NOT_REQUIRED","DELIVERED").contains(delivery.state())) executionStates.put(plan.id(),delivery.state());
        }
        model.addAttribute("configuredExecutionStates", executionStates);
        model.addAttribute("archivablePlans", rows.stream().filter(p -> archives.archivable(p.id()))
                .map(WorkflowPlan::id).collect(java.util.stream.Collectors.toSet()));
        var due = new java.util.HashMap<String, Instant>();
        for (WorkflowPlan plan : rows) archives.deleteAfter(plan.id()).ifPresent(at -> due.put(plan.id(), at));
        model.addAttribute("deleteAfterByPlan", due);
        return "ui/plans";
    }

    @GetMapping("/ui/plans/new")
    public String newPage(HttpSession session, Model model) {
        security.requireOperator(session);
        return "redirect:/ui/workflows";
    }

    @GetMapping("/ui/plans/{id}")
    public String detailPage(@PathVariable String id, Model model) {
        requireEnabled();
        var saved = plans.get(id);
        String executionState = configuredHistory == null || (!plans.steps(id).isEmpty() && factoryPlans.getObject().view(id)==null) ? null
                : me.asu.aidev.workflow.jdbc.JdbcConfiguredPlanHistoryRepository.displayState(configuredHistory.stateForList(id));
        var delivery=gitDelivery.view(id);
        var review=factoryPlans.getObject().view(id)==null ? null : factoryPlans.getObject().review(id);
        if (review!=null && !"PASSED".equals(review.state()) && "COMPLETED".equals(executionState))
            executionState="CHANGES_REQUIRED".equals(review.state())?"NEEDS_ATTENTION":"AWAITING_REVIEW";
        if (!java.util.Set.of("NOT_REQUIRED","DELIVERED").contains(delivery.state())) executionState=delivery.state();
        model.addAttribute("planDisplayState", executionState == null ? saved.state().name() : executionState);
        model.addAttribute("configuredOnly", configuredHistory != null && plans.steps(id).isEmpty()
                && factoryPlans.getObject().view(id)==null);
        model.addAttribute("planGoal", saved.spec().goal());
        model.addAttribute("page", "plans");
        model.addAttribute("planId", id);
        model.addAttribute("archived", archives.archived(id));
        model.addAttribute("deleteAfter", archives.deleteAfter(id).orElse(null));
        model.addAttribute("archivable", archives.archivable(id));
        return "ui/plan-detail";
    }

    @GetMapping("/ui/plans/{id}/tasks/{taskId}")
    public String taskPage(@PathVariable String id, @PathVariable String taskId, HttpSession session, Model model) {
        requireEnabled();
        var detail = editor.taskDetail(id, taskId);
        model.addAttribute("page", "plans");
        model.addAttribute("planId", id);
        model.addAttribute("taskDetail", detail);
        var attempt=detail.attempts().isEmpty()?null:detail.attempts().getFirst();
        var progress=attempt!=null&&security.signedIn(session)?executionRuns.taskProgress(taskId,attempt.id(),security.actor(session)):null;
        String lifecycle=detail.displayState();
        String stage=switch(lifecycle) {
            case "READY" -> "Waiting for a Worker to claim this task";
            case "BLOCKED" -> "Waiting for task prerequisites";
            case "CLAIMED" -> "Claimed; waiting for the Worker to start";
            case "WAITING_INPUT" -> "Waiting for a reply or approval";
            case "YIELDING" -> "Saving progress before waiting";
            case "CONTINUED" -> "Continued in a later task";
            case "COMPLETED" -> attempt!=null&&"REPAIR_REQUIRED".equals(attempt.verdict())?"Result needs correction":"Result recorded";
            case "FAILED" -> "Execution failed";
            case "CANCELLED" -> "Execution cancelled";
            case "INTERRUPTED" -> "Execution interrupted; result unconfirmed";
            default -> progress!=null&&progress.stage()!=null?progress.stage():"Worker activity not recorded yet";
        };
        model.addAttribute("taskStage",stage);
        model.addAttribute("taskProgress",progress);
        model.addAttribute("latestAttempt",attempt);
        model.addAttribute("claimWaitMs",attempt!=null&&attempt.attemptNo()==1?elapsed(detail.task().createdAt(),attempt.createdAt()):null);
        model.addAttribute("requiredChecks",detail.task().requiredCapabilities().contains(me.asu.aidev.workflow.application.WorkflowRuns.REQUIRED_CHECKS)
                ?editor.requiredChecks(detail,workflowRuns.getObject().requiredChecks(detail.task())):List.of());
        model.addAttribute("attemptWarningMs", attemptWarningMs);
        model.addAttribute("taskActive", switch (detail.task().state()) {
            case READY, BLOCKED, CLAIMED, RUNNING, YIELDING, WAITING_INPUT -> true;
            default -> false;
        });
        return "ui/plan-task-detail";
    }

    private static Long elapsed(Instant start,Instant end) {
        return start==null||end==null||end.isBefore(start)?null:java.time.Duration.between(start,end).toMillis();
    }

    @PostMapping("/ui/plans/{id}/archive")
    public String archive(@PathVariable String id, HttpSession session, RedirectAttributes flash) {
        security.requireOperator(session);
        try { archives.archive(id, security.actor(session)); flash.addFlashAttribute("successMessage", "Plan archived."); }
        catch (RuntimeException error) { flash.addFlashAttribute("errorMessage", error.getMessage()); }
        return "redirect:/ui/plans";
    }

    @PostMapping("/ui/plans/{id}/schedule-delete")
    public String scheduleDelete(@PathVariable String id, HttpSession session, RedirectAttributes flash) {
        security.requireAdmin(session);
        try { archives.scheduleDeletion(id, security.actor(session)); flash.addFlashAttribute("successMessage", "Plan scheduled for deletion in 30 days."); }
        catch (RuntimeException error) { flash.addFlashAttribute("errorMessage", error.getMessage()); }
        return "redirect:/ui/plans?view=archived";
    }

    @PostMapping("/ui/plans/{id}/undo-delete")
    public String undoDelete(@PathVariable String id, HttpSession session, RedirectAttributes flash) {
        security.requireAdmin(session);
        try { archives.undoDeletion(id); flash.addFlashAttribute("successMessage", "Plan deletion cancelled."); }
        catch (RuntimeException error) { flash.addFlashAttribute("errorMessage", error.getMessage()); }
        return "redirect:/ui/plans?view=archived";
    }

    @GetMapping("/api/r1/plan-editor/catalog")
    @ResponseBody
    public Catalog catalog() {
        requireEnabled();
        return new Catalog(editor.roles(), editor.templates(), fleet.dashboard(100).workers().workers());
    }

    @GetMapping("/api/r1/plan-editor/plans/{id}")
    @ResponseBody
    public WorkflowEditorService.Detail detail(@PathVariable String id) {
        requireEnabled();
        return editor.detail(id);
    }

    public record RetryTaskRequest(long planVersion, long taskVersion, String reason, boolean warningConfirmed) {}
    @GetMapping("/api/r1/plan-editor/plans/{id}/tasks/{taskId}") @ResponseBody
    public WorkflowEditorService.TaskDetail taskDetail(@PathVariable String id,@PathVariable String taskId) {
        requireEnabled();
        return editor.taskDetail(id,taskId);
    }
    public record TaskDiagnosisRequest(long taskVersion, String requestId) {}
    public record TaskDiagnosis(String executionId) {}
    @PostMapping("/api/r1/plan-editor/plans/{id}/tasks/{taskId}/diagnose") @ResponseBody
    public TaskDiagnosis diagnoseTask(@PathVariable String id,@PathVariable String taskId,
                                      @RequestBody TaskDiagnosisRequest request,HttpSession session) {
        requireWrite(session);
        return new TaskDiagnosis(editor.diagnoseTask(id,taskId,request.taskVersion(),request.requestId(),security.actor(session)));
    }
    public record ReviewRecoveryRequest(long planVersion, String taskId, long taskVersion, String reason, boolean warningConfirmed) {}
    @PostMapping("/api/r1/plan-editor/plans/{id}/factory-review")
    @ResponseBody
    public me.asu.aidev.workflow.application.FactoryPlanLifecycle.Review requestFactoryReview(
            @PathVariable String id, @RequestBody WorkflowPlanController.Version request, HttpSession session) {
        requireWrite(session);
        return factoryPlans.getObject().requestReview(id, request.version(), security.actor(session));
    }
    public record RepairAuthorizationRequest(long planVersion, String taskId, long taskVersion, String reason,
                                             String scope, String delegateWorkerId, boolean warningConfirmed, List<Image> images) {}

    @PostMapping("/api/r1/plan-editor/plans/{id}/repair-authorizations")
    @ResponseBody
    public me.asu.aidev.workflow.jdbc.JdbcWorkflowRepairAuthorizationRepository.Authorization authorizeRepair(
            @PathVariable String id, @RequestBody RepairAuthorizationRequest request, HttpSession session) {
        requireWrite(session);
        return repairs.authorize(id, request.taskId(), request.planVersion(), request.taskVersion(), request.scope(),
                request.reason(), request.delegateWorkerId(), request.warningConfirmed(), security.actor(session), request.images());
    }

    @GetMapping("/api/r1/plan-editor/plans/{id}/repair-authorizations/{authorizationId}/images")
    @ResponseBody
    public List<Image> repairImages(@PathVariable String id, @PathVariable String authorizationId, HttpSession session) {
        requireEnabled();
        security.requireOperator(session);
        return repairs.images(id, authorizationId);
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/repair-authorizations/{authorizationId}/revoke")
    @ResponseBody
    public java.util.Map<String, String> revokeRepair(@PathVariable String id, @PathVariable String authorizationId, HttpSession session) {
        requireWrite(session);
        repairs.revoke(id, authorizationId, security.actor(session));
        return java.util.Map.of("status", "REVOKED");
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/resume-review")
    @ResponseBody
    public WorkflowPlan resumeReview(@PathVariable String id, @RequestBody ReviewRecoveryRequest request, HttpSession session) {
        requireWrite(session);
        return plans.resumeReview(id, request.taskId(), request.planVersion(), request.taskVersion(),
                security.actor(session), request.reason(), request.warningConfirmed());
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/tasks/{taskId}/retry")
    @ResponseBody
    public WorkflowPlan retryTask(@PathVariable String id, @PathVariable String taskId,
                                  @RequestBody RetryTaskRequest request, HttpSession session) {
        requireWrite(session);
        return plans.retryFailedTask(id, taskId, request.planVersion(), request.taskVersion(),
                security.actor(session), request.reason(), request.warningConfirmed());
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/confirm")
    @ResponseBody
    public WorkflowPlan confirm(@PathVariable String id, @RequestBody WorkflowPlanController.Version request,
                                HttpSession session) {
        requireWrite(session);
        return editor.confirm(id, request.version(), security.actor(session));
    }
    public record DraftTarget(long version,String repositoryRef,String baseRevision) {}
    public record DraftEdit(long version,WorkflowPlanSpec plan) {}
    @GetMapping("/api/r1/plan-editor/plans/{id}/draft") @ResponseBody
    public WorkflowPlan editableDraft(@PathVariable String id,HttpSession session) {
        requireWrite(session);
        return plans.editableDraft(id,security.actor(session));
    }
    @PostMapping("/api/r1/plan-editor/plans/{id}/draft") @ResponseBody
    public WorkflowPlan editDraft(@PathVariable String id,@RequestBody DraftEdit request,HttpSession session) {
        requireWrite(session);
        return plans.editDraft(id,request.version(),request.plan(),security.actor(session));
    }
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.workflow.application.PlanLocations planLocations;
    @GetMapping("/api/r1/plan-editor/plans/{id}/location") @ResponseBody
    public me.asu.aidev.workflow.application.PlanLocations.View location(@PathVariable String id) {
        requireEnabled(); plans.get(id);
        return planLocations.view(id);
    }
    @PostMapping("/api/r1/plan-editor/plans/{id}/location/cleanup") @ResponseBody
    public java.util.Map<String,String> cleanupLocation(@PathVariable String id,HttpSession session) {
        requireWrite(session);
        if(!plans.get(id).createdBy().equals(security.actor(session))) throw new SecurityException("Plan owner required");
        planLocations.cleanup(id);
        return java.util.Map.of("state","CLEANED");
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/withdraw")
    @ResponseBody
    public WorkflowPlan withdraw(@PathVariable String id, @RequestBody WorkflowPlanController.Withdrawal request,
                                 HttpSession session) {
        requireWrite(session);
        return plans.withdraw(id, request.version(), security.actor(session), request.reason());
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/jump")
    @ResponseBody
    public WorkflowPlan jump(@PathVariable String id, @RequestBody WorkflowPlanController.Jump request,
                             HttpSession session) {
        requireWrite(session);
        return plans.jump(id, request.version(), request.targetStep(), security.actor(session), request.reason());
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/stop")
    @ResponseBody
    public WorkflowPlan stop(@PathVariable String id, @RequestBody WorkflowPlanController.Withdrawal request,
                             HttpSession session) {
        requireWrite(session);
        return plans.stop(id, request.version(), security.actor(session), request.reason());
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/complete")
    @ResponseBody
    public WorkflowPlan complete(@PathVariable String id, @RequestBody WorkflowPlanController.Withdrawal request,
                                 HttpSession session) {
        requireWrite(session);
        return plans.complete(id, request.version(), security.actor(session), request.reason());
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/cancel")
    @ResponseBody
    public WorkflowPlan cancel(@PathVariable String id, @RequestBody WorkflowPlanController.Withdrawal request,
                               HttpSession session) {
        requireWrite(session);
        return cancellation.cancel(id, request.version(), security.actor(session), request.reason());
    }

    @PostMapping("/api/r1/plan-editor/plans/{id}/resolve-stop")
    @ResponseBody
    public WorkflowPlan resolveStop(@PathVariable String id, @RequestBody WorkflowPlanController.Version request,
                                    HttpSession session) {
        requireWrite(session);
        return plans.clearStaleControl(id, request.version(), security.actor(session));
    }

    private void requireEnabled() {
        // Plans are the only supported execution flow.
    }





    private void requireWrite(HttpSession session) {
        requireEnabled();
        security.requireOperator(session);
    }

    @ExceptionHandler(WorkflowPlanService.PlanNotFound.class)
    ResponseEntity<String> notFound(WorkflowPlanService.PlanNotFound e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<String> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<String> conflict(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<String> forbidden(SecurityException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
    }

    public record Catalog(List<WorkflowEditorService.Role> roles, List<WorkflowEditorService.Template> templates,
                          List<me.asu.aidev.fleet.domain.FleetDashboard.WorkerSummary> workers) {}
}
