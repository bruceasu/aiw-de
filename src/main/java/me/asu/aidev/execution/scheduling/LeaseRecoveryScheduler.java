package me.asu.aidev.execution.scheduling;

import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.execution.guard.ManagerTaskRecovery;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Periodically requeues tasks whose external/in-process worker lease has expired. */
@Component
@ConditionalOnProperty(name = "aiwde.lease-recovery.enabled", havingValue = "true", matchIfMissing = true)
public class LeaseRecoveryScheduler {
    private final TaskExecutionService executions;
    private final ManagerTaskRecovery manager;
    private final int batchSize;

    public LeaseRecoveryScheduler(
            TaskExecutionService executions, ManagerTaskRecovery manager,
            @org.springframework.beans.factory.annotation.Value("${aiwde.lease-recovery.batch-size:100}") int batchSize) {
        this.executions = executions;
        this.manager = manager;
        this.batchSize = Math.max(1, batchSize);
    }

    @Scheduled(fixedDelayString = "${aiwde.lease-recovery.interval-ms:5000}")
    public void recover() {
        executions.recoverExpiredLeases(batchSize);
        manager.closeConfirmedLocalDeadlines(batchSize);
    }
}
