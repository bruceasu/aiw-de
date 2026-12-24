package me.asu.aidev.modelauth;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityGrantService;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.config.AgentFactorySettings;
import org.springframework.stereotype.Service;
import static me.asu.aidev.modelauth.ModelAuthContract.modelName;

/** Read-only model metadata. Never creates a Task, starts a model turn or returns credentials. */
@Service
public class FactoryModelCatalog {
    public record Query(String runtime,String apiProvider,boolean force) {
        public Query {apiProvider=apiProvider==null?"openai":apiProvider;}
    }
    public record Model(String id,String name,List<String> efforts,String defaultEffort) {}
    public record Catalog(List<Model> models,String source,String notice,long fetchedAt,boolean cached) {}
    private final AuthorityBoundary boundary;private final AuthorityGrantService grants;private final AgentFactorySettings settings;private final AuthorityRepository repo;
    private final Semaphore probes=new Semaphore(2);
    private final Map<String,Catalog> cache=new LinkedHashMap<>();
    private final PlaneModelRuntime runtime;
    public FactoryModelCatalog(AuthorityBoundary boundary,AuthorityGrantService grants,AgentFactorySettings settings,AuthorityRepository repo,PlaneModelRuntime runtime) {
        this.boundary=boundary;this.grants=grants;this.settings=settings;this.repo=repo;
        this.runtime=runtime;
    }
    String environment(String name) {return System.getenv(name);}
    private String actor() {
        String actor=boundary.human();
        if(actor==null||boundary.delegated())throw new SecurityException("MODEL_AUTH_HUMAN_REQUIRED");
        grants.human(actor,"A17_CONFIGURATION");
        return actor;
    }
    public Object context() {
        actor();
        return Map.of("apiKeyConfigured",!Objects.toString(environment("OPENAI_API_KEY"),"").isBlank(),
                "deepseekKeyConfigured",!Objects.toString(environment("DEEPSEEK_API_KEY"),"").isBlank(),
                "customEndpoint",!Objects.toString(environment("OPENAI_BASE_URL"),"").isBlank(),"scope","PLANE_LOCAL_ENVIRONMENT");
    }
    public Catalog models(Query input) {
        String actor=actor();validate(input);
        var snapshot=settings.managerRuntime();var config=snapshot.settings();
        String key=AuthorityRepository.hash(actor+"\n"+input.runtime()+"\n"+input.apiProvider()+"\n"+snapshot.revision());
        synchronized(cache) {
            var known=cache.get(key);
            if(!input.force()&&known!=null&&known.fetchedAt()+60000>System.currentTimeMillis())return new Catalog(known.models(),known.source(),known.notice(),known.fetchedAt(),true);
        }
        if(!probes.tryAcquire())throw new IllegalStateException("MODEL_DIRECTORY_BUSY");
        try {
            JsonNode raw;String source,notice;
            if(input.runtime().equals("codex-app-server")) {
                raw=codex(config);source="CODEX_RPC";notice="CODEX_CATALOG_MAY_BE_CACHED";
            } else {
                boolean deepseek=input.apiProvider().equals("deepseek");
                String token=Objects.toString(environment(deepseek?"DEEPSEEK_API_KEY":"OPENAI_API_KEY"),"");
                if(token.isBlank())throw new IllegalStateException(deepseek?"MODEL_DIRECTORY_DEEPSEEK_KEY_NOT_CONFIGURED":"MODEL_DIRECTORY_API_KEY_NOT_CONFIGURED");
                String endpoint=Objects.toString(environment("OPENAI_BASE_URL"),"");
                raw=apiModels(token,deepseek?"https://api.deepseek.com":endpoint);source=deepseek?"DEEPSEEK_API_ACCOUNT":"OPENAI_API_ACCOUNT";notice="API_DIRECTORY_INCLUDES_OTHER_MODEL_TYPES";
            }
            var result=new Catalog(parse(raw,source),source,notice,System.currentTimeMillis(),false);
            if(!Objects.equals(snapshot.revision(),settings.managerRuntime().revision()))throw new IllegalStateException("MODEL_DIRECTORY_SOURCE_CHANGED");
            synchronized(cache) {if(cache.size()>=64)cache.remove(cache.keySet().iterator().next());cache.put(key,result);}
            return result;
        } finally {probes.release();}
    }
    static void validate(Query query) {
        if(query==null||query.runtime()==null)throw new IllegalArgumentException("MODEL_DIRECTORY_SELECTION_REQUIRED");
        if(!(query.runtime().equals("codex-app-server")&&query.apiProvider().equals("openai")
                ||query.runtime().equals("openai-agents")&&Set.of("openai","deepseek").contains(query.apiProvider())))
            throw new IllegalArgumentException("MODEL_DIRECTORY_MODE_MISMATCH");
    }
    static List<Model> parse(JsonNode raw,String source) {
        if(raw==null)throw new IllegalStateException("MODEL_DIRECTORY_FORMAT_UNSUPPORTED");
        boolean codex=source.equals("CODEX_RPC"),deepseek=source.equals("DEEPSEEK_API_ACCOUNT");
        var rows=raw.path("data");if(!rows.isArray())throw new IllegalStateException("MODEL_DIRECTORY_FORMAT_UNSUPPORTED");
        var models=new LinkedHashMap<String,Model>();
        for(var row:rows) {
            if(codex&&row.path("hidden").asBoolean(false))continue;
            String id=row.path(codex?"model":"id").asText();
            if(!modelName(id))continue;
            String name=row.path("displayName").asText(id);if(name.isBlank())name=id;if(name.length()>256)name=name.substring(0,256);
            var efforts=new ArrayList<String>();
            if(codex&&row.path("supportedReasoningEfforts").isArray())for(var item:row.path("supportedReasoningEfforts")) {
                String effort=item.path("reasoningEffort").asText();if(Set.of("none","minimal","low","medium","high","xhigh").contains(effort)&&!efforts.contains(effort))efforts.add(effort);
            }
            if(deepseek&&row.path("effort").path("supported_levels").isArray())for(var item:row.path("effort").path("supported_levels")) {
                String effort=item.asText();if(Set.of("low","high","max").contains(effort)&&!efforts.contains(effort))efforts.add(effort);
            }
            String fallback=codex?row.path("defaultReasoningEffort").asText(""):deepseek?row.path("effort").path("default_level").asText(""):"";
            models.putIfAbsent(id,new Model(id,name,List.copyOf(efforts),efforts.contains(fallback)?fallback:null));
            if(models.size()>=500)break;
        }
        return List.copyOf(models.values());
    }
    private JsonNode codex(AgentFactorySettings.Settings config) {
        String executable=config==null||config.executable().isBlank()?Objects.toString(environment("AIW_CODEX_PATH"),"codex"):config.executable();
        if(executable.isBlank())executable="codex";
        var builder=runtime.command("model_catalog");
        var args=builder.command();
        args.addAll(List.of("--codex",executable));
        if(config!=null&&!config.guardHome().isBlank())args.addAll(List.of("--guard-home",config.guardHome()));
        return probe(builder,Map.of());
    }
    JsonNode apiModels(String token,String endpoint) {
        var builder=runtime.command("model_catalog");
        builder.command().add("--api");
        builder.environment().remove("OPENAI_API_KEY");
        builder.environment().remove("OPENAI_BASE_URL");
        return probe(builder,Map.of("token",token,"endpoint",endpoint));
    }
    private JsonNode probe(ProcessBuilder builder,Map<String,String> request) {
        builder.environment().keySet().removeIf(name->name.startsWith("AIW_")||name.startsWith("AIDEV_")||name.toUpperCase(Locale.ROOT).startsWith("AIWDE_")||name.startsWith("SPRING_")||Set.of("JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","JAVA_OPTS","MAVEN_OPTS").contains(name));
        builder.environment().remove("DEEPSEEK_API_KEY");
        Process process=null;
        try {
            process=builder.start();var running=process;
            var output=new CompletableFuture<byte[]>();
            Thread.ofVirtual().start(()->{try(var stream=running.getInputStream()){output.complete(stream.readNBytes(131073));}catch(Exception error){output.completeExceptionally(error);}});
            // Only the access token crosses stdin. No credential is put in argv, environment or a file.
            try(var input=process.getOutputStream()) {input.write(repo.encode(request).getBytes(StandardCharsets.UTF_8));}
            if(!process.waitFor(35,TimeUnit.SECONDS))throw new IllegalStateException("MODEL_DIRECTORY_TIMEOUT");
            byte[] bytes=output.get(2,TimeUnit.SECONDS);if(bytes.length>131072)throw new IllegalStateException("MODEL_DIRECTORY_LIMIT");
            var result=repo.decode(new String(bytes,StandardCharsets.UTF_8),JsonNode.class);
            if(process.exitValue()!=0) {
                String code=result.path("code").asText();
                throw new IllegalStateException(Set.of("MODEL_DIRECTORY_LOGIN_REQUIRED","MODEL_DIRECTORY_CODEX_UNAVAILABLE","MODEL_DIRECTORY_TIMEOUT",
                        "MODEL_DIRECTORY_ENDPOINT_INVALID","MODEL_AUTH_REMOTE_REJECTED_401","MODEL_AUTH_REMOTE_REJECTED_403","MODEL_AUTH_REMOTE_REJECTED_429").contains(code)?code:"MODEL_DIRECTORY_PROBE_FAILED");
            }
            return result;
        }catch(InterruptedException error) {Thread.currentThread().interrupt();throw new IllegalStateException("MODEL_DIRECTORY_INTERRUPTED");}
        catch(java.io.IOException|ExecutionException|TimeoutException error) {throw new IllegalStateException("MODEL_DIRECTORY_PROBE_FAILED");}
        finally {
            if(process!=null&&process.isAlive()) {process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}
        }
    }
}
