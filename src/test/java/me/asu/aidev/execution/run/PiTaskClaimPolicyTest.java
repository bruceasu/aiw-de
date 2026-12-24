package me.asu.aidev.execution.run;

import java.time.Instant;
import java.util.Set;
import me.asu.aidev.ai.application.AiProfileCatalog;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.worker.domain.*;
import me.asu.aidev.execution.application.ExecutionLocations;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PiTaskClaimPolicyTest {
    private static final String STORE = "handoff-store:" + "a".repeat(64);
    private static final Set<String> CAPS = Set.of("general-agent-v1", "general-work", "goal-discussion",
            "skill-files-v1", "platform-skill-catalog-v1", "task-materials-v1", STORE);
    private final ExecutionLocations locations = mock(ExecutionLocations.class);
    private final PiTaskClaimPolicy policy = new PiTaskClaimPolicy(locations);

    private Worker worker(String runtime, Set<String> caps) {
        var now = Instant.now();
        return new Worker(new WorkerId("pi-1"), runtime, caps, 1, 0, WorkerStatus.ACTIVE, now, now, now);
    }
    private WorkTask task(String subject, String skill, Set<String> caps, String repository) {
        var now = Instant.now();
        return new WorkTask(new TaskId("task-1"), TaskType.EXTERNAL_WORK, TaskState.READY, subject,
                "subject-1", caps, skill, "Report", repository, null, TaskPriority.NORMAL, 0, now, now);
    }
    @Test void piIsAdmittedOnlyToSupportedReportTasksAndExactStore() {
        when(locations.executionStoreCapability()).thenReturn(STORE);
        var w = worker("pi-core:openai:task", CAPS);
        var general = Set.of("general-work", "skill-files-v1", "general-agent-v1");
        assertThat(policy.canClaim(task("external-report", "general-work", general, null), w)).isTrue();
        assertThat(policy.canClaim(task("goal-discussion", "goal-discussion", Set.of("goal-discussion", "skill-files-v1"), null), w)).isFalse();
        assertThat(policy.canClaim(task("flexible-plan", "general-work", general, null), w)).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", general, "repo"), w)).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", Set.of("general-work", "execution-guard-v1"), null), w)).isFalse();
        assertThat(policy.canClaim(task("goal-discussion", "goal-discussion", Set.of("goal-discussion", "model-images-v1"), null), w)).isFalse();
        assertThat(policy.canClaim(task("goal-discussion", "goal-discussion", Set.of("goal-discussion"), null), w)).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", general, null), worker("pi-core:openai:task", Set.of("general-agent-v1", "general-work", "skill-files-v1")))).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", general, null), worker("pi-core:other:task", CAPS))).isFalse();
        var codex = worker("pi-core:codex:task", CAPS);
        assertThat(policy.canClaim(task("external-report", "general-work", general, null), codex)).isTrue();
        assertThat(policy.canClaim(task("external-report", "general-work", Set.of("general-work", "workspace-files-v1"), null), codex)).isFalse();
        assertThat(policy.canClaim(task("flexible-plan", "general-work", general, null), worker("openai-agents:task", CAPS))).isTrue();
    }
    @Test void approvedPiProfilesRequireTheExactProvider() {
        var profile = new AiProfileCatalog.Profile("deepseek", "pi-core", "model", "high", false, 1);
        assertThat(AiProfileCatalog.matches(profile, "pi-core:deepseek:task")).isTrue();
        assertThat(AiProfileCatalog.matches(profile, "pi-core:openai:task")).isFalse();
    }
}
