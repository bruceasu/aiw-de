package me.asu.aidev.execution.run;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import me.asu.aidev.ai.application.AiProfileCatalog;
import me.asu.aidev.goal.application.GoalTaskPolicy;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.worker.domain.*;
import me.asu.aidev.execution.application.ExecutionLocations;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PiTaskClaimPolicyTest {
    private static final String STORE = "handoff-store:" + "a".repeat(64);
    private static final Set<String> CAPS = Set.of("general-agent-v1", "general-work", "goal-discussion",
            "skill-files-v1", "platform-skill-catalog-v1", "task-materials-v1", "shared-http-tools-v1", STORE);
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
        assertThat(policy.canClaim(task("goal-discussion", "goal-discussion", Set.of("goal-discussion", "skill-files-v1"), null), w)).isTrue();
        assertThat(policy.canClaim(task("flexible-plan", "general-work", general, null), w)).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", general, "repo"), w)).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", Set.of("general-work", "execution-guard-v1"), null), w)).isFalse();
        assertThat(policy.canClaim(task("goal-discussion", "goal-discussion", Set.of("goal-discussion", "model-images-v1"), null), w)).isFalse();
        assertThat(policy.canClaim(task("goal-discussion", "goal-discussion", Set.of("goal-discussion", "shared-http-tools-v1"), null), w)).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", general, null), worker("pi-core:openai:task", Set.of("general-agent-v1", "general-work", "skill-files-v1")))).isFalse();
        assertThat(policy.canClaim(task("external-report", "general-work", general, null), worker("pi-core:other:task", CAPS))).isFalse();
        var codex = worker("pi-core:codex:task", CAPS);
        assertThat(policy.canClaim(task("external-report", "general-work", general, null), codex)).isTrue();
        assertThat(policy.canClaim(task("external-report", "general-work", Set.of("general-work", "shared-http-tools-v1"), null), codex)).isFalse();
        assertThat(policy.canClaim(task("flexible-plan", "general-work", general, null), worker("openai-agents:task", CAPS))).isTrue();
    }
    @Test void approvedPiProfilesAndFrozenDiscussionRequireExactProvider() {
        var p = new AiProfileCatalog.Profile("deepseek", "pi-core", "model", "high", false, 1);
        assertThat(AiProfileCatalog.matches(p, "pi-core:deepseek:task")).isTrue();
        assertThat(AiProfileCatalog.matches(p, "pi-core:openai:task")).isFalse();
        assertThat(AiProfileCatalog.matches(p, "openai-agents:deepseek:responses:task")).isFalse();
        var catalog = mock(AiProfileCatalog.class);
        when(catalog.approved(TaskType.EXTERNAL_WORK)).thenReturn(List.of(new AiProfileCatalog.NamedProfile("pi-ds", p)));
        when(catalog.hasPolicy(TaskType.EXTERNAL_WORK)).thenReturn(true);
        when(catalog.version()).thenReturn("test");
        var discussion = new GoalTaskPolicy(null, catalog);
        var frozen = discussion.freeze("pi-deepseek");
        assertThat(frozen.profiles()).hasSize(1);
        assertThat(discussion.matches(frozen, "pi-core:deepseek:task")).isTrue();
        assertThat(discussion.matches(frozen, "pi-core:openai:task")).isFalse();
        assertThatThrownBy(() -> discussion.freeze("pi-openai")).isInstanceOf(IllegalStateException.class);
        var codex = new AiProfileCatalog.Profile("codex", "pi-core", "model", "high", false, 1);
        when(catalog.approved(TaskType.EXTERNAL_WORK)).thenReturn(List.of(new AiProfileCatalog.NamedProfile("codex", codex)));
        var codexDiscussion = discussion.freeze("pi-codex");
        assertThat(discussion.matches(codexDiscussion, "pi-core:codex:task")).isTrue();
        assertThat(discussion.matches(codexDiscussion, "codex-app-server:task")).isFalse();
    }
    @Test void newDiscussionUsesWorkerCapabilityAcrossBackends() {
        var catalog = mock(AiProfileCatalog.class);
        when(catalog.version()).thenReturn("test");
        var discussion = new GoalTaskPolicy(null, catalog);
        var text = discussion.forDiscussion(List.of(), null);
        assertThat(discussion.matches(text, "pi-core:openai:task")).isTrue();
        assertThat(discussion.matches(text, "pi-core:deepseek:task")).isTrue();
        assertThat(discussion.matches(text, "pi-core:codex:task")).isTrue();
        var image = new me.asu.aidev.goal.application.GoalImages.Image("image", "image/png", "digest", "bytes");
        var vision = discussion.forDiscussion(List.of(image), null);
        assertThat(discussion.matches(vision, "pi-core:codex:task")).isFalse();
        assertThat(discussion.matches(vision, "codex-app-server:goal-discussion")).isTrue();
    }
    @Test void newDiscussionStillEnforcesApprovedProfiles() {
        var catalog = mock(AiProfileCatalog.class);
        when(catalog.version()).thenReturn("test");
        when(catalog.hasPolicy(TaskType.EXTERNAL_WORK)).thenReturn(true);
        var profile = new AiProfileCatalog.Profile("deepseek", "openai-agents", "model", "high", false, 1);
        when(catalog.approved(TaskType.EXTERNAL_WORK)).thenReturn(List.of(new AiProfileCatalog.NamedProfile("deepseek", profile)));
        var discussion = new GoalTaskPolicy(null, catalog);
        var text = discussion.forDiscussion(List.of(), null);
        assertThat(discussion.matches(text, "openai-agents:deepseek:responses:goal-discussion")).isTrue();
        assertThat(discussion.matches(text, "openai-agents:goal-discussion")).isFalse();
        assertThat(discussion.matches(text, "pi-core:codex:task")).isFalse();
    }
}
