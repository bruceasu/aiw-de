package me.asu.aidev.fleet.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only fleet/backlog projection for the whole AI workforce. */
public record FleetDashboard(
        Instant capturedAt,
        WorkerFleet workers,
        AdmissionBudget admission,
        Backlog backlog,
        ExecutionFleet execution) {


    public record AdmissionBudget(
            int maxParallelism,
            int activeLeases,
            Integer availableSlots,
            int overcommittedSlots,
            boolean saturated,
            Instant updatedAt) {}

    public record WorkerFleet(
            int total,
            int active,
            int draining,
            int offline,
            int registeredCapacity,
            int claimableCapacity,
            int activeLeases,
            int availableClaimCapacity,
            Map<String, Integer> byRuntimeType,
            List<WorkerSummary> workers) {}

    public record WorkerSummary(
            String workerId,
            String runtimeType,
            String status,
            Set<String> capabilities,
            int maxConcurrency,
            int activeLeases,
            int availableCapacity,
            Instant lastHeartbeatAt) {}

    public record Backlog(
            int unfinished,
            int blocked,
            int ready,
            int claimed,
            int running,
            int failed,
            int claimableReady,
            int unmatchedReady,
            int capacityBlockedReady,
            int fleetAdmissionBlockedReady,
            int policyBlockedReady,
            Map<String, Integer> readyByType,
            Map<String, Integer> readyCapabilityDemand,
            List<ReadyTaskSummary> readyTasks) {}

    public record ReadyTaskSummary(
            String taskId,
            String taskType,
            String subjectType,
            String subjectId,
            Set<String> requiredCapabilities,
            int priority,
            int compatibleActiveWorkers,
            int claimableWorkers,
            boolean fleetAdmissionAllowed,
            boolean policyAllowed,
            Instant createdAt) {}

    public record ExecutionFleet(
            int leasedTasks,
            int claimed,
            int running,
            int currentParallelism,
            int workerLeaseAccountingDelta,
            List<ActiveLeaseSummary> activeLeases) {}

    public record ActiveLeaseSummary(
            String taskId,
            String taskType,
            String subjectType,
            String subjectId,
            String workerId,
            String state,
            int attemptNo,
            Instant leaseExpiresAt) {}
}
