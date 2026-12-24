package me.asu.aidev.webconsole.domain;

import java.util.ArrayList;
import java.util.List;
import me.asu.aidev.fleet.domain.FleetDashboard;

/** Bounded browser view over a Fleet snapshot; the dashboard remains the authority for totals. */
public record WebConsoleFleetDetail(
        List<ReadyItem> readyTasks,
        List<FleetDashboard.ActiveLeaseSummary> activeLeases) {
    public static WebConsoleFleetDetail from(FleetDashboard fleet) {
        List<ReadyItem> ready = fleet.backlog().readyTasks().stream().map(task -> {
            List<String> blockers = new ArrayList<>();
            if (!task.policyAllowed()) blockers.add("Policy");
            if (task.compatibleActiveWorkers() == 0) blockers.add("No compatible active Worker");
            else if (task.claimableWorkers() == 0) blockers.add("Worker capacity");
            if (!task.fleetAdmissionAllowed()) blockers.add("Fleet admission");
            if (blockers.isEmpty()) blockers.add("Claimable in this snapshot");
            return new ReadyItem(task, List.copyOf(blockers));
        }).toList();
        return new WebConsoleFleetDetail(ready, fleet.execution().activeLeases());
    }

    public record ReadyItem(FleetDashboard.ReadyTaskSummary task, List<String> blockers) {}
}
