package me.asu.aidev.work.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import me.asu.aidev.authority.AuthorityGrantService;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.guard.ExecutionAccounting;
import me.asu.aidev.execution.guard.ExecutionGuard;
import me.asu.aidev.execution.guard.GuardContract;
import me.asu.aidev.execution.guard.TaskChecks;
import me.asu.aidev.execution.skills.SkillFiles;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.worker.application.TeamMembers;
import me.asu.aidev.execution.application.ExecutionLocations;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class TaskWorkspace {
    private static final Set<String> REQUIRED_CAPABILITIES = Set.of(GuardContract.CAPABILITY, "workspace-files-v1",
            "workflow-skill-bundles-v1", "worker-loop-v1");
    private static final String PROFILE = "workspace-work";
    private final ExecutionAccounting accounting;
    private final ExecutionGuard guard;
    private final AuthorityGrantService grants;
    private final SkillFiles skills;
    private final TeamMembers members;
    private final Path workerProfile;
    private final ExecutionLocations locations;

    public TaskWorkspace(ExecutionAccounting accounting, ExecutionGuard guard, AuthorityGrantService grants,
                         SkillFiles skills, TeamMembers members, ExecutionLocations locations,
                         @Value("${aiwde.agent-factory.worker-root:../employ}") String workerRoot) {
        this.accounting = accounting;
        this.guard = guard;
        this.grants = grants;
        this.skills = skills;
        this.members = members;
        this.locations = locations;
        this.workerProfile = Path.of(workerRoot, "profiles", PROFILE + ".toml");
    }

    Set<String> capabilities(List<GuardContract.Command> checks, List<String> automaticCommands) {
        var required = new HashSet<>(REQUIRED_CAPABILITIES);
        required.add(locations.executionStoreCapability());
        if (!checks.isEmpty()) {
            required.add("guarded-command-v1");
            required.add(TaskChecks.CAPABILITY);
        }
        if (!automaticCommands.isEmpty()) required.add(TaskChecks.AUTOMATIC_CAPABILITY);
        return required;
    }

    boolean budgetRequired() {
        return accounting.enforced();
    }

    static boolean enabled(WorkTask task) {
        return WorkTaskService.direct(task) && PROFILE.equals(task.skillRef())
                && task.requiredCapabilities().contains(GuardContract.CAPABILITY);
    }

    void authorize(TaskId task, String actor, List<GuardContract.Command> checks, GuardContract.Budget budget,
                   List<String> automaticCommands) {
        if (budgetRequired() && (budget == null || !budget.configured()))
            throw new IllegalArgumentException("Workspace tasks need a configured budget in enforced accounting mode");
        if (budget != null && budget.configured()
                && (budget.tasks() < 1 || budget.timeMs() < budget.attemptTimeMs() || budget.costMicros() < budget.attemptCostMicros()))
            throw new IllegalArgumentException("Budget must cover the task and at least one attempt");
        String owner = grants.bind(actor);
        var tools = EnumSet.of(GuardContract.Tool.READ, GuardContract.Tool.SEARCH,
                GuardContract.Tool.WRITE, GuardContract.Tool.MODEL);
        if (!checks.isEmpty()) tools.add(GuardContract.Tool.COMMAND);
        var rules = tools.stream().map(tool -> new GuardContract.Rule(tool, "workspace", ".")).toList();
        guard.confirm(new GuardContract.Policy(GuardContract.PROTOCOL, owner, task.value(), 1L,
                Long.MAX_VALUE, rules, checks, budget, 1, automaticCommands));
    }

    void freeze(TaskId task, TeamMembers.Profile member) {
        var refs = new ArrayList<GuardContract.FrozenRef>();
        for (var bundle : skills.payload(task.value(), "pre-dispatch").packages())
            refs.add(new GuardContract.FrozenRef("skill", bundle.ref(), bundle.version(), bundle.assetDigest()));
        var materials = members.materials(member, List.of());
        for (int index = 0; index < materials.size(); index++) {
            var material = materials.get(index);
            refs.add(new GuardContract.FrozenRef(material.kind(), "task-source-" + index, "1", material.digest()));
        }
        String profile = profileDigest();
        refs.add(new GuardContract.FrozenRef("worker-profile", PROFILE, "1", profile));
        guard.bind(task.value(), new GuardContract.Bind(task.value(), 1L, task.value(), profile, refs));
    }

    private String profileDigest() {
        try {
            String source = Files.notExists(workerProfile)
                    ? new ClassPathResource("plane-runtime/profiles/" + PROFILE + ".toml").getContentAsString(StandardCharsets.UTF_8)
                    : Files.readString(workerProfile, StandardCharsets.UTF_8);
            return AuthorityRepository.hash(source.replace("\r\n", "\n"));
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read the Coding Agent workspace profile", error);
        }
    }

    void checkReplay(WorkTask task, List<GuardContract.Command> checks, GuardContract.Budget budget,
                     List<String> automaticCommands) {
        var original = guard.context(task.id().value()).originalPolicy();
        if (!original.commands().equals(checks))
            throw new IllegalStateException("This request already has different required checks");
        if (!original.automaticCommands().equals(automaticCommands))
            throw new IllegalStateException("This request already has different command approvals");
        var requested = budget == null ? new GuardContract.Budget(null,null,null,0,0,null) : budget;
        if (!original.budget().equals(requested))
            throw new IllegalStateException("This request already has a different budget");
    }

    void checkRetry(TaskId task) {
        if (!guard.canClaim(task.value()))
            throw new IllegalStateException("Workspace authorization, budget or operation outcome prevents retry");
    }

    GuardContract.Delivery delivery(String json) {
        return guard.decode(json, GuardContract.Delivery.class);
    }
}
