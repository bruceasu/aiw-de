package me.asu.aidev.execution.config;

import java.io.IOException;
import me.asu.aidev.work.application.ImageAttachments;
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
    public record SkillDraft(String title,String content,String language,List<ImageAttachments.Image> images) {}
    public record Assessment(String requestId,String kind,String advice,String content) {}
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

    public Assessment reviewSkill(String actor,SkillDraft draft) {
        if(draft==null||draft.title()==null||draft.title().isBlank()||draft.title().length()>160
                ||draft.content()==null||draft.content().isBlank())
            throw new IllegalArgumentException("Enter the Skill name and draft before asking the manager.");
        if(draft.content().length()>32768)
            throw new IllegalArgumentException("Manager input is too large. Shorten the draft and try again.");
        return assess(actor,"PLATFORM_SKILLS","skill",draft.language(),Map.of("title",draft.title(),"content",draft.content()),
                ImageAttachments.checked(draft.images()));
    }

    public Assessment acceptTask(String actor, String taskId, Map<String,String> evidence) {
        return assess(actor, "TASK:" + taskId, "task_acceptance", "zh", evidence);
    }

    private Assessment assess(String actor,String target,String mode,String language,Map<String,String> draft) {
        return assess(actor,target,mode,language,draft,List.of());
    }

    private Assessment assess(String actor,String target,String mode,String language,Map<String,String> draft,List<ImageAttachments.Image> images) {
        var manager=managerRuntime();
        var settings=manager.settings();
        String id=UUID.randomUUID().toString();
        var payload=new LinkedHashMap<String,Object>(Map.of("requestId",id,"mode",mode,"draft",draft,
                "language","zh".equals(language)?"Chinese":"English","settings",modelSettings(settings)));
        byte[] request=repo.encode(payload).getBytes(StandardCharsets.UTF_8);
        // Acceptance includes the task, worker report, check receipts and JSON framing.
        if(request.length>(mode.equals("task_acceptance")?737_280:32_768))
            throw new IllegalArgumentException("Manager input is too large. Shorten the draft and try again.");
        if(!images.isEmpty()) {
            payload.put("images",ImageAttachments.checked(images));
            request=repo.encode(payload).getBytes(StandardCharsets.UTF_8);
        }
        if(!running.tryAcquire())throw new IllegalStateException("The manager is already evaluating another request.");
        try {
            repo.audit(target,null,id,actor,"MANAGER_ADVICE_REQUESTED",mode+" "+"manager-runtime");
            var output=invoke(request,Assessment.class);
            boolean validDraft=switch (mode) {
                case "skill" -> "SKILL".equals(output.kind())&&output.content()!=null&&!output.content().isBlank();
                case "task_acceptance" -> output.content()==null && output.kind()!=null
                        && Set.of("ACCEPTED","CHANGES_REQUIRED","INSUFFICIENT_EVIDENCE").contains(output.kind())
                        && output.advice()!=null && output.advice().length()<=2000 && output.advice().indexOf(0)<0;
                default -> false;
            };
            if(!id.equals(output.requestId())||output.advice()==null||output.advice().isBlank()||output.advice().length()>4000
                    ||!validDraft)
                throw new IllegalStateException("Invalid manager response.");
            if(mode.equals("task_acceptance") && !manager.revision().equals(factory.managerRuntime().revision()))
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

    private AgentFactorySettings.ManagerRuntime managerRuntime() {
        var manager=factory.managerRuntime();
        if(manager.settings()==null)throw new IllegalStateException("Configure an enabled manager profile.");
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
