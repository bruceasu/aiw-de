package me.asu.aidev.webconsole.protocol.http;

import me.asu.aidev.fleet.application.FleetDashboardService;
import me.asu.aidev.fleet.application.FleetAdmissionBudgetService;
import me.asu.aidev.webconsole.domain.WebConsoleFleetDetail;
import java.util.NoSuchElementException;
import me.asu.aidev.webconsole.domain.WorkerIdentity;
import me.asu.aidev.fleet.domain.FleetDashboard;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.ModelAndView;

/** R9 Web Console query controller. Mutation handlers live in WebConsoleActionController. */
@Controller
@RequestMapping
public class WebConsoleController {
    private final FleetDashboardService dashboards;
    private final FleetAdmissionBudgetService scheduling;

    public WebConsoleController(FleetDashboardService dashboards, FleetAdmissionBudgetService scheduling) {
        this.dashboards = dashboards;
        this.scheduling = scheduling;
    }

    @GetMapping("/")
    public String root() { return "redirect:/ui"; }

    @GetMapping("/ui")
    public String dashboard(Model model) {
        model.addAttribute("fleet", dashboards.dashboard(100));
        return "ui/desktop";
    }

    @GetMapping("/ui/workers")
    public String workers(Model model) {
        model.addAttribute("page", "workers");
        var fleet = dashboards.dashboard(100);
        model.addAttribute("fleet", fleet);
        model.addAttribute("fleetDetail", WebConsoleFleetDetail.from(fleet));
        model.addAttribute("workerIdentities", identities(fleet.workers().workers()));
        return "ui/workers";
    }

    private static Map<String, WorkerIdentity> identities(List<FleetDashboard.WorkerSummary> workers) {
        return workers.stream().collect(Collectors.toMap(FleetDashboard.WorkerSummary::workerId,
                worker -> WorkerIdentity.forId(worker.workerId())));
    }

    @GetMapping("/ui/approvals")
    public String approvals(Model model) {
        return "redirect:/ui/questions";
    }

    @GetMapping("/ui/system")
    public String system(Model model) {
        model.addAttribute("page", "system");
        model.addAttribute("fleet", dashboards.dashboard(100));
        model.addAttribute("fleetSchedulingEvents", scheduling.recentEvents(50));
        return "ui/system";
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(NoSuchElementException.class)
    public ModelAndView notFound(NoSuchElementException error) {
        ModelAndView view = new ModelAndView("ui/not-found");
        view.setStatus(org.springframework.http.HttpStatus.NOT_FOUND);
        view.addObject("message", error.getMessage());
        view.addObject("page", "plans");
        return view;
    }
}
