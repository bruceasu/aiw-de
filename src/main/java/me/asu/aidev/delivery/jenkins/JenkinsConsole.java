package me.asu.aidev.delivery.jenkins;

import jakarta.servlet.http.HttpSession;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.NoSuchElementException;

@Controller
final class JenkinsConsole {
    private final JenkinsDelivery delivery;
    private final WebConsoleSecurityService security;

    JenkinsConsole(JenkinsDelivery delivery, WebConsoleSecurityService security) {
        this.delivery = delivery;
        this.security = security;
    }

    record JobRequest(String job, String requestId, boolean confirmed) {}
    record ReleaseRequest(String job, String taskId, String revision, String requestId, boolean confirmed) {}
    record Resolution(Long queueId, String deployedRevision, String evidence, boolean confirmed) {}

    @GetMapping("/ui/jenkins")
    String page(HttpSession session, Model model) {
        security.requireOperator(session);
        model.addAttribute("canAdmin", security.role(session).canAdmin());
        model.addAttribute("csrfToken", security.ensureCsrf(session));
        return "ui/jenkins";
    }

    @GetMapping("/api/r1/jenkins")
    @ResponseBody Object overview(HttpSession session, @RequestParam(required=false) String task) {
        security.requireOperator(session);
        String actor = security.actor(session);
        return Map.of("settings", delivery.settings(), "jobs", delivery.targets(actor),
                "operations", delivery.operations(actor, task));
    }

    @PostMapping("/api/r1/jenkins/jobs")
    @ResponseBody Object register(HttpSession session, @RequestBody JobRequest request) {
        security.requireAdmin(session);
        return Map.of("job", delivery.register(security.actor(session), request.job()));
    }

    @PostMapping("/api/r1/jenkins/jobs/create")
    @ResponseBody Object create(HttpSession session, @RequestBody JobRequest request) {
        security.requireAdmin(session);
        requireConfirmation(request.confirmed());
        return delivery.create(security.actor(session), request.requestId(), request.job());
    }

    @PostMapping("/api/r1/jenkins/releases")
    @ResponseBody Object release(HttpSession session, @RequestBody ReleaseRequest request) {
        security.requireApprover(session);
        requireConfirmation(request.confirmed());
        return delivery.build(security.actor(session), request.requestId(), request.job(), request.taskId(), request.revision());
    }

    @PostMapping("/api/r1/jenkins/operations/{id}/refresh")
    @ResponseBody Object refresh(HttpSession session, @PathVariable String id) {
        security.requireOperator(session);
        return delivery.refresh(security.actor(session), id);
    }

    @PostMapping("/api/r1/jenkins/operations/{id}/recover-queue")
    @ResponseBody Object recoverQueue(HttpSession session, @PathVariable String id, @RequestBody Resolution request) {
        security.requireApprover(session);
        requireConfirmation(request.confirmed());
        if (request.queueId() == null) throw new IllegalArgumentException("A Queue ID is required");
        return delivery.recoverQueue(security.actor(session), id, request.queueId());
    }

    @PostMapping("/api/r1/jenkins/operations/{id}/confirm-no-effect")
    @ResponseBody Object confirmNoEffect(HttpSession session, @PathVariable String id, @RequestBody Resolution request) {
        security.requireAdmin(session);
        requireConfirmation(request.confirmed());
        return delivery.confirmNoEffect(security.actor(session), id, request.evidence());
    }

    @PostMapping("/api/r1/jenkins/operations/{id}/verify-deployment")
    @ResponseBody Object verifyDeployment(HttpSession session, @PathVariable String id, @RequestBody Resolution request) {
        security.requireApprover(session);
        requireConfirmation(request.confirmed());
        return delivery.verifyDeployment(security.actor(session), id, request.deployedRevision(), request.evidence());
    }

    private static void requireConfirmation(boolean confirmed) {
        if (!confirmed) throw new IllegalArgumentException("Review and confirm the operation");
    }

    @ExceptionHandler(SecurityException.class) @ResponseBody ResponseEntity<?> denied() {
        return ResponseEntity.status(403).body(Map.of("error", "Jenkins operation not authorized"));
    }

    @ExceptionHandler(NoSuchElementException.class) @ResponseBody ResponseEntity<?> missing() {
        return ResponseEntity.status(404).body(Map.of("error", "Job, task or operation not found"));
    }

    @ExceptionHandler(IllegalArgumentException.class) @ResponseBody ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.unprocessableContent().body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class) @ResponseBody ResponseEntity<?> conflict(IllegalStateException error) {
        return ResponseEntity.status(409).body(Map.of("error", error.getMessage()));
    }
}
