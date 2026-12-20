package me.asu.aidev.execution.config;

import java.io.IOException;
import me.asu.aidev.goal.application.GoalImages;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityGrantService;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.modelauth.PlaneModelRuntime;
import org.springframework.stereotype.Service;

/** Runs bounded, model-only manager requests. */
@Service
public class ManagerProfileSelection {
    public record Request(String task,List<String> candidates) {}
    public record Result(String requestId,String profileId,long version,String reason) {}
    public record SkillDraft(String title,String content,String language,List<GoalImages.Image> images) {}
    public record Assessment(String requestId,String kind,String advice,String content) {}
    public record CheckCase(String id,String requirements,String report) {}
    public record Grade(String id,String verdict,String reason) {}
    public record Comparison(String profileId,long profileVersion,String model,List<Grade> baseline,List<Grade> proposed) {}
    private record Grades(String requestId,List<Grade> ratings) {}
    private record Output(String requestId,String profileId,String reason) {}
    private static class InferenceFailure extends IllegalStateException {
        InferenceFailure(String reason) {super(reason);}
    }
    private final AgentFactorySettings factory;
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final AuthorityGrantService grants;
    private final PlaneModelRuntime runtime;
    private final Semaphore running=new Semaphore(1);
    private final LinkedHashSet<ProcessHandle> remainingProcesses=new LinkedHashSet<>();

    public ManagerProfileSelection(AgentFactorySettings factory,AuthorityRepository repo,AuthorityBoundary boundary,
            AuthorityGrantService grants,PlaneModelRuntime runtime) {
        this.factory=factory;this.repo=repo;this.boundary=boundary;this.grants=grants;
        this.runtime=runtime;
    }

    public Result choose(Request input) {
        String actor=boundary.human();grants.identityHuman(actor);
        return choose(input,actor,"AGENT_FACTORY");
    }

    public Result chooseForWorkflow(String workflowId,Request input) {
        return choose(input,"control-plane:manager","WORKFLOW:"+workflowId);
    }

    private Result choose(Request input,String actor,String target) {
        if(input==null||input.task()==null||input.task().isBlank()||input.task().length()>4000
                ||input.candidates()==null||input.candidates().isEmpty()||input.candidates().size()>16)
            throw new IllegalArgumentException("Select up to sixteen enabled profiles and describe the task.");
        var profiles=factory.runtimeProfiles();
        var candidates=profiles.items().stream().filter(p->p.enabled()&&input.candidates().contains(p.id())).toList();
        if(candidates.size()!=input.candidates().size())throw new IllegalArgumentException("A candidate profile is unavailable.");
        String id=UUID.randomUUID().toString();
        if(candidates.size()==1) {
            var candidate=candidates.getFirst();
            repo.audit(target,null,id,actor,"MANAGER_SELECTION_RECORDED",candidate.id());
            return new Result(id,candidate.id(),candidate.version(),"Only one enabled candidate matches.");
        }
        var manager=managerProfile(profiles);
        var settings=manager.settings();
        byte[] request=repo.encode(Map.of("requestId",id,"task",input.task(),"candidates",candidates.stream().map(p->Map.of(
                "id",p.id(),"runtime",p.settings().runtime(),"model",p.settings().model(),"effort",p.settings().effort(),
                "provider",p.settings().apiProvider(),"protocol",p.settings().apiProtocol())).toList(),
                "settings",modelSettings(settings))).getBytes(StandardCharsets.UTF_8);
        if(request.length>32768)throw new IllegalArgumentException("Manager input is too large.");
        if(!running.tryAcquire())throw new IllegalStateException("The manager is already evaluating another request.");
        try {
            repo.audit(target,null,id,actor,"MANAGER_SELECTION_REQUESTED",manager.id());
            Output output=invoke(request,Output.class);
            if(!id.equals(output.requestId())||output.reason()==null||output.reason().isBlank()||output.reason().length()>512)
                throw new IllegalStateException("Invalid manager response.");
            var selected=candidates.stream().filter(p->p.id().equals(output.profileId())).findFirst()
                    .orElseThrow(()->new IllegalStateException("Manager selected an unavailable profile."));
            if(!profiles.revision().equals(factory.runtimeProfiles().revision()))
                throw new IllegalStateException("Profiles changed during manager inference. Choose again.");
            repo.audit(target,null,id,actor,"MANAGER_SELECTION_RECORDED",selected.id());
            return new Result(id,selected.id(),selected.version(),output.reason().strip());
        } catch(RuntimeException failure) {
            repo.audit(target,null,id,actor,"MANAGER_SELECTION_FAILED",failure instanceof InferenceFailure?failure.getMessage():
                    "Inference failed or the candidate snapshot changed.");
            throw failure;
        } finally {
            running.release();
        }
    }

    public Assessment assessWish(String actor,String wishId,String title,String body,String missing,String answers,String language) {
        if(body==null||body.isBlank())throw new IllegalArgumentException("Describe your wish before asking the manager.");
        return assess(actor,"GOAL:"+wishId,"wish",language,Map.of("title",title,"body",body,"openQuestions",missing,"clarificationAnswers",answers));
    }

    public Assessment reviewSkill(String actor,SkillDraft draft) {
        if(draft==null||draft.title()==null||draft.title().isBlank()||draft.title().length()>160
                ||draft.content()==null||draft.content().isBlank())
            throw new IllegalArgumentException("Enter the Skill name and draft before asking the manager.");
        if(draft.content().length()>32768)
            throw new IllegalArgumentException("Manager input is too large. Shorten the draft and try again.");
        return assess(actor,"PLATFORM_SKILLS","skill",draft.language(),Map.of("title",draft.title(),"content",draft.content()),
                GoalImages.checked(draft.images()));
    }

    public Assessment acceptTask(String actor, String taskId, Map<String,String> evidence) {
        return assess(actor, "TASK:" + taskId, "task_acceptance", "zh", evidence);
    }

    /** Keep each version in a fresh model-only session. Neither call receives labels or the other result. */
    public Comparison compareSkill(String actor,String proposalId,String baseline,String candidate,
                                   List<CheckCase> cases,String language) {
        if(cases.size()<2 || cases.size()>6 || cases.stream().anyMatch(c->c.requirements().isBlank() || c.report().isBlank()))
            throw new IllegalArgumentException("Each case needs requirements and a report.");
        var profiles=factory.runtimeProfiles();
        var manager=managerProfile(profiles);
        String first=UUID.randomUUID().toString(), second=UUID.randomUUID().toString();
        byte[] before=checkRequest(first,manager.settings(),baseline,cases,language);
        byte[] after=checkRequest(second,manager.settings(),candidate,cases,language);
        if(!running.tryAcquire())throw new IllegalStateException("The manager is already evaluating another request.");
        String target="IMPROVEMENT:"+proposalId;
        try {
            repo.audit(target,null,first,actor,"MANAGER_SKILL_COMPARISON_REQUESTED",manager.id()+" v"+manager.version());
            var original=grade(profiles,first,before,cases);
            var proposed=grade(profiles,second,after,cases);
            repo.audit(target,null,first,actor,"MANAGER_SKILL_COMPARISON_RECORDED",second);
            return new Comparison(manager.id(),manager.version(),manager.settings().model(),original,proposed);
        } catch(RuntimeException error) {
            repo.audit(target,null,first,actor,"MANAGER_SKILL_COMPARISON_FAILED","No complete comparison.");
            throw error;
        } finally {
            running.release();
        }
    }

    private byte[] checkRequest(String id,AgentFactorySettings.Settings settings,String content,
                                List<CheckCase> cases,String language) {
        byte[] bytes=repo.encode(Map.of("requestId",id,"mode","skill_eval","settings",modelSettings(settings),
                "language","zh".equals(language)?"Chinese":"English","draft",Map.of("skill",content,"cases",cases)))
                .getBytes(StandardCharsets.UTF_8);
        if(bytes.length>65_536)throw new IllegalArgumentException("Skill evaluation input is too large.");
        return bytes;
    }

    private List<Grade> grade(AgentFactorySettings.RuntimeProfiles profiles,String id,byte[] request,List<CheckCase> cases) {
        var result=invoke(request,Grades.class);
        if(!profiles.revision().equals(factory.runtimeProfiles().revision()))
            throw new IllegalStateException("Profiles changed during the comparison. Review the manager settings.");
        if(!id.equals(result.requestId()) || result.ratings()==null || result.ratings().size()!=cases.size())
            throw new IllegalStateException("Incomplete manager comparison.");
        var ratings=new LinkedHashMap<String,Grade>();
        for(var rating:result.ratings()) {
            if(rating==null || !("PASS".equals(rating.verdict()) || "REPAIR_REQUIRED".equals(rating.verdict()))
                    || rating.reason()==null || rating.reason().isBlank() || rating.reason().length()>512
                    || rating.reason().indexOf(0)>=0 || ratings.put(rating.id(),rating)!=null)
                throw new IllegalStateException("Invalid manager rating.");
        }
        if(!ratings.keySet().equals(cases.stream().map(CheckCase::id).collect(java.util.stream.Collectors.toSet())))
            throw new IllegalStateException("Manager case IDs do not match.");
        return cases.stream().map(c->ratings.get(c.id())).toList();
    }

    public Assessment discussWish(String actor,String wish,String language,Map<String,String> context) {
        return assess(actor,"GOAL:"+wish,"wish_chat",language,context);
    }

    public Assessment discussWish(String actor,String wish,String language,Map<String,String> context,List<GoalImages.Image> images) {
        return assess(actor,"GOAL:"+wish,"wish_chat",language,context,images);
    }

    public Assessment assessWish(String actor,String wish,String title,String body,String missing,String answers,String language,List<GoalImages.Image> images) {
        if(images.isEmpty())return assessWish(actor,wish,title,body,missing,answers,language);
        return assess(actor,"GOAL:"+wish,"wish",language,Map.of("title",title,"body",body,"openQuestions",missing,"clarificationAnswers",answers),images);
    }

    private Assessment assess(String actor,String target,String mode,String language,Map<String,String> draft) {
        return assess(actor,target,mode,language,draft,List.of());
    }

    private Assessment assess(String actor,String target,String mode,String language,Map<String,String> draft,List<GoalImages.Image> images) {
        var profiles=factory.runtimeProfiles();
        var manager=managerProfile(profiles);
        var settings=manager.settings();
        String id=UUID.randomUUID().toString();
        var payload=new LinkedHashMap<String,Object>(Map.of("requestId",id,"mode",mode,"draft",draft,
                "language","zh".equals(language)?"Chinese":"English","settings",modelSettings(settings)));
        byte[] request=repo.encode(payload).getBytes(StandardCharsets.UTF_8);
        // Acceptance includes the task, worker report, check receipts and JSON framing.
        if(request.length>(mode.equals("task_acceptance")?737_280:32_768))
            throw new IllegalArgumentException("Manager input is too large. Shorten the draft and try again.");
        if(!images.isEmpty()) {
            payload.put("images",GoalImages.checked(images));
            request=repo.encode(payload).getBytes(StandardCharsets.UTF_8);
        }
        if(!running.tryAcquire())throw new IllegalStateException("The manager is already evaluating another request.");
        try {
            repo.audit(target,null,id,actor,"MANAGER_ADVICE_REQUESTED",mode+" "+manager.id());
            var output=invoke(request,Assessment.class);
            boolean validDraft=switch (mode) {
                case "skill" -> "SKILL".equals(output.kind())&&output.content()!=null&&!output.content().isBlank();
                case "task_acceptance" -> output.content()==null && output.kind()!=null
                        && Set.of("ACCEPTED","CHANGES_REQUIRED","INSUFFICIENT_EVIDENCE").contains(output.kind())
                        && output.advice()!=null && output.advice().length()<=2000 && output.advice().indexOf(0)<0;
                default -> (output.content()==null||mode.equals("wish_chat")&&!output.content().isBlank()
                        &&output.content().length()<=16000&&output.content().indexOf(0)<0)&&output.kind()!=null
                        &&Set.of("WORKFLOW","SKILL","TASK","MIXED","NEEDS_CLARIFICATION").contains(output.kind());
            };
            if(!id.equals(output.requestId())||output.advice()==null||output.advice().isBlank()||output.advice().length()>4000
                    ||!validDraft)
                throw new IllegalStateException("Invalid manager response.");
            if(mode.equals("task_acceptance") && !profiles.revision().equals(factory.runtimeProfiles().revision()))
                throw new IllegalStateException("Manager profile changed during acceptance.");
            repo.audit(target,null,id,actor,"MANAGER_ADVICE_RECORDED",mode+" "+output.kind());
            return output;
        } catch(RuntimeException failure) {
            repo.audit(target,null,id,actor,"MANAGER_ADVICE_FAILED",failure instanceof InferenceFailure?failure.getMessage():"Invalid or unavailable manager response.");
            throw failure;
        } finally {
            running.release();
        }
    }

    private AgentFactorySettings.RuntimeProfile managerProfile(AgentFactorySettings.RuntimeProfiles profiles) {
        var manager=profiles.items().stream().filter(p->p.enabled()&&p.id().equals(profiles.managerDefaultId())).findFirst()
                .orElseThrow(()->new IllegalStateException("Configure an enabled manager profile."));
        if(manager.settings().credentialRef()!=null)
            throw new IllegalStateException("Select a manager profile that uses local Codex or a local API key.");
        return manager;
    }

    private Map<String,String> modelSettings(AgentFactorySettings.Settings settings) {
        return Map.of("provider",settings.runtime(),"model",settings.model(),"effort",settings.effort(),
                "executable",settings.executable(),"apiProvider",settings.apiProvider(),"apiProtocol",settings.apiProtocol());
    }

    private <T> T invoke(byte[] request,Class<T> responseType) {
        stopModelProcesses();
        Path directory=null;
        try {
            directory=Files.createTempDirectory("aiw-manager-");
            var builder=runtime.command("manager_model").directory(directory.toFile());
            var inherited=new LinkedHashMap<>(builder.environment());builder.environment().clear();
            for(String name:List.of("PATH","SystemRoot","WINDIR","TEMP","TMP","HOME","USERPROFILE","LOCALAPPDATA","APPDATA",
                    "PATHEXT","CODEX_HOME","OPENAI_API_KEY","DEEPSEEK_API_KEY","OPENAI_BASE_URL","SSL_CERT_FILE","SSL_CERT_DIR")) {
                var value=inherited.get(name);if(value!=null)builder.environment().put(name,value);
            }
            builder.environment().put("PYTHONUTF8","1");
            Process process=builder.start();
            remainingProcesses.add(process.toHandle());
            var read=new FutureTask<>(()->{
                try(var stdin=process.getOutputStream()){stdin.write(request);}
                return process.getInputStream().readNBytes(32769);
            });
            Thread.ofVirtual().start(read);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(125);
            byte[] result;
            while(true) {
                observeModelProcesses();
                long remaining=deadline-System.nanoTime();
                if(remaining<=0)throw new TimeoutException();
                try {
                    result=read.get(Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(100)),TimeUnit.NANOSECONDS);
                    break;
                } catch(TimeoutException waiting) {
                    if(System.nanoTime()>=deadline)throw waiting;
                }
            }
            if(result.length>32768||!process.waitFor(2,TimeUnit.SECONDS))
                throw new InferenceFailure("The manager did not return a usable recommendation.");
            String response=new String(result,StandardCharsets.UTF_8);
            if(process.exitValue()!=0) {
                String reason=process.exitValue()==2?switch(response) {
                    case "MANAGER_MODEL_CONNECTION_UNSUPPORTED" -> "The manager profile uses an unsupported model protocol.";
                    case "MANAGER_DEEPSEEK_KEY_REQUIRED" -> "The manager requires a DeepSeek API key in the Plane environment.";
                    case "MANAGER_OPENAI_KEY_REQUIRED" -> "The manager requires an OpenAI API key in the Plane environment.";
                    default -> response.matches("CODEX_[A-Z0-9_]{1,90}")
                            ? "Manager Codex failed (" + response + ")."
                            : "The manager did not return a usable recommendation.";
                }:"The manager did not return a usable recommendation.";
                throw new InferenceFailure(reason);
            }
            var output=repo.decode(response,responseType);
            if(output==null)throw new IllegalStateException("The manager returned an empty recommendation.");
            return output;
        } catch(TimeoutException failure) {
            throw new InferenceFailure("Manager inference timed out.");
        } catch(IOException|ExecutionException failure) {
            throw new InferenceFailure("The manager model process was unavailable.");
        } catch(InterruptedException failure) {
            Thread.currentThread().interrupt();throw new IllegalStateException("Manager inference was interrupted.");
        } finally {
            try {stopModelProcesses();}
            finally {if(directory!=null)try {Files.deleteIfExists(directory);} catch(IOException ignored) { }}
        }
    }

    private void observeModelProcesses() {
        for(var handle:List.copyOf(remainingProcesses)) {
            if(handle.isAlive())handle.descendants().forEach(remainingProcesses::add);
        }
    }

    private void stopModelProcesses() {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        boolean interrupted=Thread.interrupted();
        try {
            while(!remainingProcesses.isEmpty()) {
                observeModelProcesses();
                remainingProcesses.removeIf(handle->!handle.isAlive());
                if(remainingProcesses.isEmpty())return;
                if(System.nanoTime()>=deadline)
                    throw new InferenceFailure("Manager process tree exit is unconfirmed. Wait for the prior model process to stop.");
                for(var handle:List.copyOf(remainingProcesses).reversed())handle.destroyForcibly();
                try {Thread.sleep(25);}
                catch(InterruptedException stop) {interrupted=true;}
            }
        } finally {
            if(interrupted)Thread.currentThread().interrupt();
        }
    }
}
