package me.asu.aidev.execution.config;

import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.ai.application.AiProfileCatalog;
import me.asu.aidev.execution.guard.*;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.work.application.*;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.worker.port.WorkerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static me.asu.aidev.execution.config.ConfigurationContract.*;
import me.asu.aidev.execution.config.ConfigurationContract.Error;

/** Preparation is not an Attempt. No model, process, command or network runs in this transaction. */
@Service
public class AgentFactory {
    private final AuthorityRepository repo;
    private final AiProfileCatalog ai;
    private final AgentFactorySettings factorySettings;

    public AgentFactory(AuthorityRepository repo, AiProfileCatalog ai, AgentFactorySettings factorySettings) {
        this.repo = repo;
        this.ai = ai;
        this.factorySettings = factorySettings;
    }

    public List<AiProfileCatalog.NamedProfile> supportedProfiles() {
        return (factorySettings==null?ai.approved(TaskType.EXTERNAL_WORK):factorySettings.profiles()).stream()
                .filter(p->Set.of("openai-agents","codex-app-server").contains(p.profile().runtime())
                    && AiProfileCatalog.supportsWorkerRuntime(p.profile())).toList();
    }
    public record Details(List<String> missing,List<String> recoveryActions) {}

    private Preparation view(Map<String,Object> row) {
        var details=repo.decode(String.valueOf(row.get("details_json")),Details.class);
        return new Preparation(String.valueOf(row.get("intent_id")),((Number)row.get("intent_version")).longValue(),((Number)row.get("generation")).longValue(),State.valueOf(String.valueOf(row.get("state"))),
                row.get("config_json")==null?null:repo.decode(String.valueOf(row.get("config_json")),PreparedConfigRef.class),row.get("error_code")==null?null:Error.valueOf(String.valueOf(row.get("error_code"))),
                (String)row.get("task_id"),details.missing(),details.recoveryActions());
    }
    public List<Preparation> preparations(String owner) { return repo.jdbc().queryForList("SELECT * FROM execution_preparation WHERE owner_id=? ORDER BY intent_id,intent_version",owner).stream().map(this::view).toList(); }
}
