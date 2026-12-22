package me.asu.aidev.execution.run;

import java.util.Set;
import me.asu.aidev.execution.port.WorkerTaskClaimPolicy;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.worker.domain.Worker;
import me.asu.aidev.execution.application.ExecutionLocations;
import org.springframework.stereotype.Component;

/** External report-only Pi Worker. Native/guarded workflow execution stays on verified adapters. */
@Component
public class PiTaskClaimPolicy implements WorkerTaskClaimPolicy {
    private static final Set<String> RUNTIMES = Set.of("pi-core:openai:task", "pi-core:deepseek:task", "pi-core:codex:task");
    private static final Set<String> CAPABILITIES = Set.of("general-agent-v1", "general-work", "goal-discussion",
            "skill-files-v1", "platform-skill-catalog-v1", "task-materials-v1", "shared-http-tools-v1");
    private final ExecutionLocations locations;
    public PiTaskClaimPolicy(ExecutionLocations locations) { this.locations = locations; }

    public static boolean runtime(String runtime) { return RUNTIMES.contains(runtime); }
    @Override public boolean canClaim(WorkTask task) { return true; }
    @Override public boolean canClaim(WorkTask task, Worker worker) {
        if (!worker.runtimeType().startsWith("pi-core:")) return true;
        if (!runtime(worker.runtimeType()) || !worker.capabilities().contains("general-agent-v1")
                || !worker.capabilities().contains(locations.executionStoreCapability())
                || task.type() != TaskType.EXTERNAL_WORK || task.requiresWorkspace()
                || Set.of("flexible-plan", "price-source-repair", "workflow-recommendation").contains(task.subjectType())
                || !CAPABILITIES.containsAll(task.requiredCapabilities())
                || !worker.supports(task.requiredCapabilities())) return false;
        var caps = task.requiredCapabilities();
        if ("pi-core:codex:task".equals(worker.runtimeType()) && caps.contains("shared-http-tools-v1")) return false;
        if ("goal-discussion".equals(task.subjectType())) {
            return "goal-discussion".equals(task.skillRef()) && caps.contains("goal-discussion")
                    && !caps.contains("general-work") && !caps.contains("shared-http-tools-v1");
        }
        return caps.contains("general-work") && !caps.contains("goal-discussion")
                && ("general-work".equals(task.skillRef()) || "engineering-artifact-protocol".equals(task.skillRef()));
    }
}
