package me.asu.aidev.fleet.jdbc;

import me.asu.aidev.fleet.domain.FleetAdmissionBudget;
import me.asu.aidev.fleet.domain.FleetDashboard;
import me.asu.aidev.fleet.port.FleetAdmissionBudgetRepository;
import me.asu.aidev.fleet.port.FleetDashboardRepository;
import me.asu.aidev.work.domain.CapabilitySetCodec;
import me.asu.aidev.worker.domain.WorkerLiveness;
import me.asu.aidev.worker.domain.WorkerStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcFleetDashboardRepository implements FleetDashboardRepository {
    private final JdbcTemplate jdbc;
    private final FleetAdmissionBudgetRepository admissionBudgets;

    public JdbcFleetDashboardRepository(JdbcTemplate jdbc, FleetAdmissionBudgetRepository admissionBudgets) {
        this.jdbc = jdbc;
        this.admissionBudgets = admissionBudgets;
    }

    @Override
    public FleetDashboard project(int detailLimit) {
        Instant capturedAt = Instant.now();
        List<WorkerRow> workerRows = workers(capturedAt);
        List<TaskRow> unfinishedTasks = unfinishedTasks();
        FleetAdmissionBudget admissionBudget = admissionBudgets.snapshot();

        FleetDashboard.WorkerFleet workers = workerFleet(workerRows, detailLimit);
        FleetDashboard.AdmissionBudget admission = new FleetDashboard.AdmissionBudget(
                admissionBudget.maxParallelism(), admissionBudget.activeLeases(), admissionBudget.availableSlots(),
                admissionBudget.overcommittedSlots(), admissionBudget.saturated(), admissionBudget.updatedAt());
        FleetDashboard.Backlog backlog = backlog(unfinishedTasks, workerRows, admissionBudget, detailLimit);
        FleetDashboard.ExecutionFleet execution = executionFleet(unfinishedTasks, workers.activeLeases(), detailLimit);
        return new FleetDashboard(capturedAt, workers, admission, backlog, execution);
    }

    private List<WorkerRow> workers(Instant capturedAt) {
        return jdbc.query("""
                SELECT id,runtime_type,capabilities,max_concurrency,active_leases,status,
                       last_heartbeat_at_epoch_ms
                  FROM worker
                 WHERE retired_at_epoch_ms IS NULL
                 ORDER BY id
                """, (rs, n) -> new WorkerRow(
                rs.getString("id"), rs.getString("runtime_type"), CapabilitySetCodec.decode(rs.getString("capabilities")),
                rs.getInt("max_concurrency"), rs.getInt("active_leases"),
                WorkerLiveness.observedStatus(WorkerStatus.valueOf(rs.getString("status")),
                        Instant.ofEpochMilli(rs.getLong("last_heartbeat_at_epoch_ms")), capturedAt).name(),
                Instant.ofEpochMilli(rs.getLong("last_heartbeat_at_epoch_ms"))));
    }

    private List<TaskRow> unfinishedTasks() {
        return jdbc.query("""
                SELECT wt.id,wt.task_type,wt.state,wt.subject_type,wt.subject_id,
                       wt.required_capabilities,wt.priority,wt.current_worker_id,wt.attempt_no,
                       wt.lease_expires_at_epoch_ms,wt.created_at_epoch_ms,
                       CASE WHEN EXISTS(SELECT 1 FROM task_member_assignment mt
                         JOIN worker_team_member tm ON tm.id=mt.member_id
                         WHERE mt.task_id=wt.id AND tm.state<>'ACTIVE') THEN FALSE ELSE TRUE END AS team_allowed
                  FROM work_task wt
                 WHERE wt.state NOT IN ('COMPLETED','CANCELLED','CONTINUED')
                 ORDER BY wt.priority DESC,wt.created_at_epoch_ms,wt.id
                """, (rs, n) -> new TaskRow(
                rs.getString("id"), rs.getString("task_type"), rs.getString("state"),
                rs.getString("subject_type"), rs.getString("subject_id"),
                CapabilitySetCodec.decode(rs.getString("required_capabilities")), rs.getInt("priority"),
                rs.getString("current_worker_id"), rs.getInt("attempt_no"), instant(rs, "lease_expires_at_epoch_ms"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_ms")), rs.getBoolean("team_allowed")));
    }

    private static FleetDashboard.WorkerFleet workerFleet(List<WorkerRow> rows, int detailLimit) {
        int active = 0, draining = 0, offline = 0;
        int registeredCapacity = 0, claimableCapacity = 0, activeLeases = 0, available = 0;
        Map<String, Integer> byRuntime = new LinkedHashMap<>();
        List<FleetDashboard.WorkerSummary> summaries = new ArrayList<>();
        for (WorkerRow row : rows) {
            registeredCapacity += row.maxConcurrency();
            activeLeases += row.activeLeases();
            byRuntime.merge(row.runtimeType(), 1, Integer::sum);
            switch (row.status()) {
                case "ACTIVE" -> {
                    active++;
                    claimableCapacity += row.maxConcurrency();
                    available += Math.max(0, row.maxConcurrency() - row.activeLeases());
                }
                case "DRAINING" -> draining++;
                case "OFFLINE" -> offline++;
                default -> throw new IllegalStateException("unknown worker status: " + row.status());
            }
            summaries.add(new FleetDashboard.WorkerSummary(
                    row.id(), row.runtimeType(), row.status(), row.capabilities(), row.maxConcurrency(), row.activeLeases(),
                    "ACTIVE".equals(row.status()) ? Math.max(0, row.maxConcurrency() - row.activeLeases()) : 0,
                    row.lastHeartbeatAt()));
        }
        summaries.sort(Comparator.comparingInt((FleetDashboard.WorkerSummary w) -> workerStatusRank(w.status()))
                .thenComparing(FleetDashboard.WorkerSummary::workerId));
        return new FleetDashboard.WorkerFleet(
                rows.size(), active, draining, offline, registeredCapacity, claimableCapacity, activeLeases, available,
                Map.copyOf(byRuntime), limited(summaries, detailLimit));
    }

    private static FleetDashboard.Backlog backlog(List<TaskRow> tasks, List<WorkerRow> workers,
                                                    FleetAdmissionBudget fleetAdmission, int detailLimit) {
        int blocked = 0, ready = 0, claimed = 0, running = 0, failed = 0;
        int claimableReady = 0, unmatchedReady = 0, capacityBlockedReady = 0;
        int fleetAdmissionBlockedReady = 0, policyBlockedReady = 0;
        Map<String, Integer> readyByType = new LinkedHashMap<>();
        Map<String, Integer> capabilityDemand = new LinkedHashMap<>();
        List<FleetDashboard.ReadyTaskSummary> readyTasks = new ArrayList<>();

        List<WorkerRow> activeWorkers = workers.stream().filter(w -> "ACTIVE".equals(w.status())).toList();
        for (TaskRow task : tasks) {
            switch (task.state()) {
                case "BLOCKED", "WAITING_INPUT" -> blocked++;
                case "READY" -> ready++;
                case "CLAIMED" -> claimed++;
                case "RUNNING", "YIELDING" -> running++;
                case "FAILED" -> failed++;
                default -> throw new IllegalStateException("unexpected unfinished task state: " + task.state());
            }
            if (!"READY".equals(task.state())) continue;

            readyByType.merge(task.taskType(), 1, Integer::sum);
            task.requiredCapabilities().forEach(capability -> capabilityDemand.merge(capability, 1, Integer::sum));

            boolean policyAllowed = task.teamAllowed();
            boolean fleetAdmissionAllowed = !fleetAdmission.saturated();
            int compatibleWorkers = 0;
            int claimableWorkers = 0;
            for (WorkerRow worker : activeWorkers) {
                if (!worker.supports(task.requiredCapabilities())) continue;
                compatibleWorkers++;
                if (worker.activeLeases() < worker.maxConcurrency()) claimableWorkers++;
            }

            if (!policyAllowed) policyBlockedReady++;
            else if (compatibleWorkers == 0) unmatchedReady++;
            else if (claimableWorkers == 0) capacityBlockedReady++;
            else if (!fleetAdmissionAllowed) fleetAdmissionBlockedReady++;
            else claimableReady++;

            readyTasks.add(new FleetDashboard.ReadyTaskSummary(
                    task.id(), task.taskType(), task.subjectType(), task.subjectId(), task.requiredCapabilities(), task.priority(),
                    compatibleWorkers, claimableWorkers, fleetAdmissionAllowed, policyAllowed, task.createdAt()));
        }

        readyTasks.sort(Comparator.comparingInt(FleetDashboard.ReadyTaskSummary::priority).reversed()
                .thenComparing(FleetDashboard.ReadyTaskSummary::createdAt)
                .thenComparing(FleetDashboard.ReadyTaskSummary::taskId));
        return new FleetDashboard.Backlog(
                tasks.size(), blocked, ready, claimed, running, failed,
                claimableReady, unmatchedReady, capacityBlockedReady, fleetAdmissionBlockedReady, policyBlockedReady,
                Map.copyOf(readyByType), Map.copyOf(capabilityDemand), limited(readyTasks, detailLimit));
    }

    private static FleetDashboard.ExecutionFleet executionFleet(
            List<TaskRow> tasks, int workerActiveLeaseCount, int detailLimit) {
        int claimed = 0, running = 0;
        List<FleetDashboard.ActiveLeaseSummary> leases = new ArrayList<>();
        for (TaskRow task : tasks) {
            if (!holdsLease(task)) continue;
            if ("CLAIMED".equals(task.state())) claimed++;
            else running++;
            leases.add(new FleetDashboard.ActiveLeaseSummary(
                    task.id(), task.taskType(), task.subjectType(), task.subjectId(), task.currentWorkerId(), task.state(),
                    task.attemptNo(), task.leaseExpiresAt()));
        }
        leases.sort(Comparator.comparing((FleetDashboard.ActiveLeaseSummary l) -> l.leaseExpiresAt(),
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(FleetDashboard.ActiveLeaseSummary::taskId));
        int leasedTasks = claimed + running;
        return new FleetDashboard.ExecutionFleet(
                leasedTasks, claimed, running, running, workerActiveLeaseCount - leasedTasks, limited(leases, detailLimit));
    }

    private static boolean holdsLease(TaskRow task) {
        return switch (task.state()) {
            case "CLAIMED", "RUNNING", "YIELDING" -> true;
            default -> false;
        };
    }

    private static int workerStatusRank(String status) {
        return switch (status) {
            case "ACTIVE" -> 0;
            case "DRAINING" -> 1;
            case "OFFLINE" -> 2;
            default -> 3;
        };
    }

    private static <T> List<T> limited(List<T> source, int limit) {
        return List.copyOf(source.subList(0, Math.min(source.size(), limit)));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Number value = (Number) rs.getObject(column);
        return value == null ? null : Instant.ofEpochMilli(value.longValue());
    }

    private record WorkerRow(String id, String runtimeType, Set<String> capabilities, int maxConcurrency,
                             int activeLeases, String status, Instant lastHeartbeatAt) {
        boolean supports(Set<String> required) {
            return capabilities.contains("*") || capabilities.containsAll(required);
        }
    }

    private record TaskRow(String id, String taskType, String state, String subjectType, String subjectId,
                           Set<String> requiredCapabilities, int priority, String currentWorkerId, int attemptNo,
                           Instant leaseExpiresAt, Instant createdAt, boolean teamAllowed) {}

}
