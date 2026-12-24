package me.asu.aidev.fleet;

import me.asu.aidev.execution.application.TaskClaimService;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.worker.application.RegisterWorkerCommand;
import me.asu.aidev.worker.application.WorkerService;
import me.asu.aidev.worker.domain.WorkerId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("sqlite")
class WorkerPullSchedulingIT {
    private static final Path DB;
    static {
        try {
            DB = Files.createTempFile("r8-s9-scheduling-", ".db");
            Files.deleteIfExists(DB);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB.toAbsolutePath());
        registry.add("aiwde.approval.policy.mode", () -> "MANUAL");
    }

    @Autowired WorkTaskService taskService;
    @Autowired WorkTaskRepository taskRepository;
    @Autowired WorkerService workers;
    @Autowired TaskClaimService claims;

    @Test
    void pullSchedulerHonorsPrioritySpreadsEqualPriorityAcrossOwnersAndAgesLongWaitingWork() {
        // 1. Explicit business priority wins over creation order.
        var normal = submit("r8s9-priority-normal", "web:alpha", "sched-priority", TaskPriority.NORMAL);
        var critical = submit("r8s9-priority-critical", "web:alpha", "sched-priority", TaskPriority.CRITICAL);
        WorkerId priorityWorker = register("r8s9-priority-worker", Set.of("sched-priority", "skill-files-v1"), 1);
        var priorityClaim = claims.claimNext(priorityWorker).orElseThrow();
        assertThat(priorityClaim.task().id()).isEqualTo(critical.id()).isNotEqualTo(normal.id());

        // 2. Equal-priority work is spread across owners by active lease count.
        submit("r8s9-fair-a", "web:alpha", "sched-fair", TaskPriority.HIGH);
        submit("r8s9-fair-b", "web:beta", "sched-fair", TaskPriority.HIGH);
        submit("r8s9-fair-a-extra-1", "web:alpha", "sched-fair", TaskPriority.HIGH);
        submit("r8s9-fair-a-extra-2", "web:alpha", "sched-fair", TaskPriority.HIGH);
        WorkerId fairWorker = register("r8s9-fair-worker", Set.of("sched-fair", "skill-files-v1"), 2);
        var fairFirst = claims.claimNext(fairWorker).orElseThrow();
        var fairSecond = claims.claimNext(fairWorker).orElseThrow();
        assertThat(fairFirst.task().subjectId()).isNotEqualTo(fairSecond.task().subjectId());
        assertThat(Set.of(fairFirst.task().subjectId(), fairSecond.task().subjectId()))
                .containsExactlyInAnyOrder("web:alpha", "web:beta");

        // 3. Waiting-time aging eventually prevents a lower-priority READY task from starving forever.
        Instant now = Instant.now();
        taskRepository.insert(new WorkTask(
                new TaskId("R8S9-AGED-LOW"), TaskType.REQUIREMENT_ANALYSIS, TaskState.READY,
                "SCHEDULER_TEST", "aging-low", Set.of("sched-aging"), "r8s9-aging", "Old low priority",
                null, null, TaskPriority.LOW, 0,
                now.minus(9, ChronoUnit.HOURS), now.minus(9, ChronoUnit.HOURS)));
        taskRepository.insert(new WorkTask(
                new TaskId("R8S9-RECENT-HIGH"), TaskType.REQUIREMENT_ANALYSIS, TaskState.READY,
                "SCHEDULER_TEST", "aging-high", Set.of("sched-aging"), "r8s9-aging", "Recent high priority",
                null, null, TaskPriority.HIGH, 0, now, now));

        WorkerId agingWorker = register("r8s9-aging-worker", Set.of("sched-aging"), 1);
        var agingClaim = claims.claimNext(agingWorker).orElseThrow();
        assertThat(agingClaim.task().id().value()).isEqualTo("R8S9-AGED-LOW");
    }

    private WorkTask submit(String id, String owner, String capability, TaskPriority priority) {
        return taskService.create(new CreateWorkTaskCommand(new TaskId(id), TaskType.EXTERNAL_WORK,
                WorkTaskService.USER_TASK, owner, Set.of(capability), "general-work",
                "Exercise worker scheduling " + id, priority, Set.of()));
    }

    private WorkerId register(String id, Set<String> capabilities, int maxConcurrency) {
        WorkerId workerId = new WorkerId(id);
        workers.register(new RegisterWorkerCommand(workerId, "test", capabilities, maxConcurrency));
        return workerId;
    }
}
