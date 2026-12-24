package me.asu.aidev.webconsole.protocol.http;

import jakarta.servlet.http.HttpSession;
import me.asu.aidev.fleet.application.FleetAdmissionBudgetService;
import me.asu.aidev.worker.application.WorkerService;
import me.asu.aidev.worker.domain.WorkerId;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/ui")
public class WebConsoleActionController {
    private final FleetAdmissionBudgetService scheduling;
    private final WorkerService workers;
    private final WebConsoleSecurityService security;

    public WebConsoleActionController(FleetAdmissionBudgetService scheduling, WorkerService workers, WebConsoleSecurityService security) {
        this.scheduling = scheduling;
        this.workers = workers;
        this.security = security;
    }

    @PostMapping("/workers/{workerId}/drain")
    public String drainWorker(@PathVariable String workerId, HttpSession session, RedirectAttributes flash) {
        security.requireOperator(session);
        return execute(flash, "redirect:/ui/workers", "Worker is draining and will receive no new work.",
                () -> workers.drain(new WorkerId(workerId)));
    }

    @PostMapping("/workers/{workerId}/offline")
    public String offlineWorker(@PathVariable String workerId, HttpSession session, RedirectAttributes flash) {
        security.requireOperator(session);
        return execute(flash, "redirect:/ui/workers", "Worker marked offline.",
                () -> workers.offline(new WorkerId(workerId)));
    }

    @PostMapping("/system/fleet-scheduling")
    public String fleetScheduling(@RequestParam int maxParallelism,
                                  @RequestParam(required = false) String reason,
                                  HttpSession session, RedirectAttributes flash) {
        security.requireOperator(session);
        return execute(flash, "redirect:/ui/system", "Fleet scheduling limit updated.",
                () -> scheduling.updateMaxParallelism(maxParallelism, security.actor(session), reason));
    }

    private static String execute(RedirectAttributes flash, String redirect, String success, Runnable operation) {
        try {
            operation.run();
            flash.addFlashAttribute("successMessage", success);
        } catch (RuntimeException e) {
            flash.addFlashAttribute("errorMessage", message(e));
        }
        return redirect;
    }

    private static String message(RuntimeException e) {
        String value = e.getMessage();
        return value == null || value.isBlank() ? e.getClass().getSimpleName() : value;
    }
}
