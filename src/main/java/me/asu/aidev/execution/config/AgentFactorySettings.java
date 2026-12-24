package me.asu.aidev.execution.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import me.asu.aidev.ai.application.AiProfileCatalog;
import me.asu.aidev.authority.*;
import me.asu.aidev.work.domain.TaskType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AgentFactorySettings {
    public record Settings(String runtime,String model,String effort,boolean automaticWorkers,String python,String executable,String guardHome,String credentialRef,Long credentialVersion,String apiProvider,String apiProtocol) {
        public Settings(String runtime,String model,String effort,boolean automaticWorkers,String python,String executable,String guardHome,String credentialRef,Long credentialVersion) {
            this(runtime,model,effort,automaticWorkers,python,executable,guardHome,credentialRef,credentialVersion,"openai","responses");
        }
        public Settings(String runtime,String model,String effort,boolean automaticWorkers,String python,String executable,String guardHome) {
            this(runtime,model,effort,automaticWorkers,python,executable,guardHome,null,null);
        }
        public Settings {
            apiProvider=apiProvider==null?"openai":apiProvider;
            apiProtocol=apiProtocol==null?"responses":apiProtocol;
            if(!Set.of("openai","deepseek").contains(apiProvider)||!Set.of("responses","chat-completions").contains(apiProtocol))throw new IllegalArgumentException("请选择支持的模型服务商与 API 协议。");
            if(!"openai-agents".equals(runtime)&&(!apiProvider.equals("openai")||!apiProtocol.equals("responses")))throw new IllegalArgumentException("Codex 不使用 API 服务商与协议设置。");
            if(credentialRef!=null&&!credentialRef.isBlank()&&(!apiProvider.equals("openai")||!apiProtocol.equals("responses")))throw new IllegalArgumentException("ChatGPT OAuth 仅用于 OpenAI Responses，不能用于其他服务商或协议。");
            if(credentialRef!=null&&credentialRef.isBlank())credentialRef=null;
            if(credentialRef==null)credentialVersion=null;
            else if(!credentialRef.matches("MC-[0-9a-f-]{36}")||credentialVersion==null||credentialVersion<1)throw new IllegalArgumentException("MODEL_CONNECTION_REQUIRED");
            if(runtime==null||!Set.of("codex-app-server","openai-agents").contains(runtime))throw new IllegalArgumentException("请选择支持的模型运行时。");
            if(!me.asu.aidev.modelauth.ModelAuthContract.modelName(model))throw new IllegalArgumentException("请填写模型名称。");
            var efforts=runtime.equals("codex-app-server")?Set.of("none","minimal","low","medium","high","xhigh")
                :apiProvider.equals("deepseek")?Set.of("default","none","low","high","max"):Set.of("default","none","minimal","low","medium","high","xhigh","max");
            if(effort==null||!efforts.contains(effort))throw new IllegalArgumentException("此服务商与协议不支持所选推理强度。");
            for(String value:List.of(Objects.toString(python,""),Objects.toString(executable,""),Objects.toString(guardHome,"")))
                if(value.length()>2048||value.indexOf('\n')>=0||value.indexOf('\r')>=0||value.indexOf('\0')>=0)throw new IllegalArgumentException("启动路径无效。");
            python=python==null||python.isBlank()?"python":python.strip();executable=Objects.toString(executable,"").strip();guardHome=Objects.toString(guardHome,"").strip();
        }
        public String workerRuntime() {return runtime+":"+(runtime.equals("openai-agents")&&(apiProvider.equals("deepseek")||apiProtocol.equals("chat-completions"))?apiProvider+":"+apiProtocol+":":"");}
    }
    public record RuntimeProfile(String id,long version,boolean enabled,Settings settings,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String displayName) {
        public RuntimeProfile(String id,long version,boolean enabled,Settings settings) {
            this(id,version,enabled,settings,null);
        }
        public String label() {return Objects.requireNonNullElse(displayName,id);}
    }
    public record ManagerRuntime(String revision,long version,Settings settings) {}
    public record ManagerRuntimeChange(String expectedRevision,Settings settings) {}

    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final AuthorityGrantService grants;

    public AgentFactorySettings(AuthorityRepository repo,AuthorityBoundary boundary,AuthorityGrantService grants) {
        this.repo=repo;this.boundary=boundary;this.grants=grants;
    }

    public ManagerRuntime managerRuntime() {
        return repo.jdbc().query("""
                SELECT revision,value_json FROM app_config
                 WHERE namespace='execution' AND scope='system' AND config_key='manager-runtime'
                """,(row,index)->new ManagerRuntime(Long.toString(row.getLong("revision")),row.getLong("revision"),
                        repo.decode(row.getString("value_json"),Settings.class)))
                .stream().findFirst().orElse(new ManagerRuntime("initial",0,null));
    }

    public ManagerRuntime state() {
        grants.identityHuman(boundary.human());
        return managerRuntime();
    }

    @Transactional public ManagerRuntime saveManagerRuntime(ManagerRuntimeChange input) {
        grants.human(boundary.human(),"A17_CONFIGURATION");boundary.lock();
        if(input==null||input.settings()==null||input.settings().credentialRef()!=null||input.settings().automaticWorkers())
            throw new IllegalArgumentException("Select a manager profile that uses local Codex or a local API key.");
        var prior=managerRuntime();
        if(!prior.revision().equals(input.expectedRevision()))
            throw new IllegalStateException("工厂配置已变化，请重新读取后编辑。");
        if(input.settings().equals(prior.settings()))return prior;
        long version=Math.incrementExact(prior.version());
        var next=new ManagerRuntime(Long.toString(version),version,input.settings());
        repo.jdbc().update("""
                INSERT INTO app_config(namespace,scope,config_key,revision,value_json,updated_ms)
                VALUES('execution','system','manager-runtime',?,?,?)
                ON CONFLICT(namespace,scope,config_key) DO UPDATE SET
                    revision=excluded.revision,value_json=excluded.value_json,updated_ms=excluded.updated_ms
                """,version,repo.encode(next.settings()),System.currentTimeMillis());
        return next;
    }
}
