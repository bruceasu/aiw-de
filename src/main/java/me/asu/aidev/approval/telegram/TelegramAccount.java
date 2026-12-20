package me.asu.aidev.approval.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityGrantService;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TelegramAccount {
    private static final long LINK_MS = 300_000;
    private static final long DRAFT_MS = 900_000;
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final AuthorityGrantService owners;
    private final WebConsoleSecurityService security;
    private final WorkTaskService tasks;
    private final TelegramSettings settings;
    private final SecureRandom random=new SecureRandom();
    private final String planeUrl;

    public TelegramAccount(AuthorityRepository repo, AuthorityBoundary boundary, AuthorityGrantService owners,
                           WebConsoleSecurityService security, WorkTaskService tasks,
                           TelegramSettings settings,
                           @Value("${aiwde.questions.telegram.plane-url:}") String planeUrl) {
        this.repo = repo;
        this.boundary = boundary;
        this.owners = owners;
        this.security = security;
        this.tasks = tasks;
        this.settings=settings;
        this.planeUrl = planeUrl.strip().replaceFirst("/+$", "");
    }

    record Status(boolean enabled,boolean linked,boolean hasToken,boolean connected) {}
    record Reply(String chat, String text) {}
    record Notice(String botId,String attemptId, String chat, String text) {}
    private record Binding(String owner, String actor, String chat, long generation) {}

    Status status(String actor) {
        var state=settings.state();
        boolean linked=accountBot()!=null? !bindings("b.actor=?",actor).isEmpty()
                : !repo.jdbc().queryForList("""
                        SELECT a.owner_id FROM telegram_account a JOIN question_telegram_binding b ON b.owner_id=a.owner_id
                        WHERE b.actor=? AND b.enabled=TRUE AND a.binding_generation=b.generation
                        """,String.class,actor).isEmpty();
        return new Status(state.enabled(),linked,state.hasToken(),accountBot()!=null);
    }

    private TelegramSettings.Bot accountBot() {
        var bot=settings.state().active();
        return bot!=null && bot.accounts()?bot:null;
    }

    public boolean verifiedOwner(String owner) {
        return bindings("b.owner_id=?",owner).stream()
                .anyMatch(binding->!security.currentOperatorAuthority(binding.actor()).isEmpty());
    }

    @Transactional public String issue(String actor,String sessionId) {
        requireOperator(actor);
        boundary.lock();
        var bot=accountBot();
        if(bot==null)throw new IllegalStateException("Telegram Bot is not connected.");
        if (status(actor).linked()) throw new IllegalStateException("Unlink the current chat first.");
        String owner=owners.bind(actor);
        String nonce=UUID.randomUUID().toString().replace("-", "");
        repo.jdbc().update("""
                INSERT INTO telegram_pairing(owner_id,bot_id,session_digest,nonce_digest,expires_ms)
                VALUES(?,?,?,?,?) ON CONFLICT(owner_id) DO UPDATE SET bot_id=excluded.bot_id,
                    session_digest=excluded.session_digest,nonce_digest=excluded.nonce_digest,
                    expires_ms=excluded.expires_ms,chat_id=NULL,otp_digest=NULL,attempts=0
                """,owner,bot.id(),AuthorityRepository.hash(sessionId),AuthorityRepository.hash(nonce),System.currentTimeMillis()+LINK_MS);
        return nonce;
    }

    @Transactional public void unlink(String actor) {
        requireOperator(actor);
        boundary.lock();
        var found=repo.jdbc().queryForList("SELECT id FROM authority_owner WHERE actor=?",String.class,actor);
        if(found.isEmpty())return;
        String owner=found.getFirst();
        repo.jdbc().update("DELETE FROM telegram_pairing WHERE owner_id=?",owner);
        repo.jdbc().update("DELETE FROM telegram_account WHERE owner_id=?",owner);
        repo.jdbc().update("DELETE FROM telegram_task_draft WHERE owner_id=?",owner);
        repo.jdbc().update("UPDATE question_telegram_binding SET enabled=FALSE,generation=generation+1 WHERE owner_id=?",owner);
        invalidate(owner);
    }

    private void invalidate(String owner) {
        repo.jdbc().update("UPDATE question_telegram_outbox SET state='INVALIDATED' WHERE owner_id=? AND state<>'INVALIDATED'",owner);
        repo.jdbc().update("UPDATE telegram_task_notice SET state='SKIPPED',summary='' WHERE owner_id=? AND state='READY'",owner);
    }

    private void requireOperator(String actor) {
        if (!security.loginConfigured() || security.currentOperatorAuthority(actor).isEmpty())
            throw new SecurityException("Telegram requires a signed-in Plane administrator.");
    }

    Map<String,String> project(JsonNode update,String botId) {
        var bot=accountBot();
        if(bot==null || !bot.id().equals(botId) || !security.loginConfigured())return Map.of();
        var message = update.path("message");
        String chat = message.path("chat").path("id").asText("");
        String user = message.path("from").path("id").asText("");
        if (!"private".equals(message.path("chat").path("type").asText()) || !chat.matches("[1-9][0-9]{0,18}")
                || !chat.equals(user) || message.path("from").path("is_bot").asBoolean(false)) return Map.of();
        String text = message.path("text").asText("").strip();
        if (text.matches("/(?:start|link) [a-f0-9]{32}"))
            return Map.of("kind","ACCOUNT_LINK","chat",chat,"digest",AuthorityRepository.hash(text.split(" ",2)[1]));
        if (!text.equals("/start") && !text.equals("/help") && !text.startsWith("/task ")
                && !text.equals("/confirm") && !text.startsWith("/confirm ")) return Map.of();
        if (text.length()>8006) return Map.of();
        var current = bindings("b.chat_id=? AND b.user_id=?",chat,user);
        if (current.size()!=1) return Map.of();
        var binding = current.getFirst();
        return Map.of("kind","ACCOUNT_COMMAND","chat",chat,"text",text,"owner",binding.owner(),
                "generation",Long.toString(binding.generation()));
    }

    @Transactional public Reply receive(String botId,long updateId, Map<String,?> event) {
        boundary.lock();
        var bot=accountBot();
        if(bot==null || !bot.id().equals(botId))return null;
        String chat=(String)event.get("chat");
        if("ACCOUNT_LINK".equals(event.get("kind")))return sendCode(botId,chat,(String)event.get("digest"));
        var current = bindings("b.chat_id=? AND b.user_id=?",chat,chat);
        if (current.size()!=1) return null;
        var binding = current.getFirst();
        if (!binding.owner().equals(event.get("owner")) || !Long.toString(binding.generation()).equals(event.get("generation"))) return null;
        requireOperator(binding.actor());
        String text = (String)event.get("text");
        if (text.startsWith("/task ")) return draft(binding,updateId,text.substring(6).strip());
        if (text.equals("/confirm")) return confirm(binding,null,updateId);
        if (text.startsWith("/confirm ")) return confirm(binding,text.substring(9).strip(),updateId);
        return new Reply(chat,"Use /task followed by the instruction, then /confirm to create your latest draft.");
    }

    private Reply sendCode(String botId,String chat,String digest) {
        String otp=String.format(java.util.Locale.ROOT,"%06d",random.nextInt(1_000_000));
        int updated=repo.jdbc().update("""
                UPDATE telegram_pairing SET chat_id=?,otp_digest=?
                WHERE bot_id=? AND nonce_digest=? AND expires_ms>? AND chat_id IS NULL
                """,chat,AuthorityRepository.hash(digest+"\n"+otp),botId,digest,System.currentTimeMillis());
        return updated==1?new Reply(chat,"Your AIW-DE verification code is "+otp+". Enter it in Plane to finish linking.")
                :new Reply(chat,"This link has expired or already sent a code. Start a new link in Plane if needed.");
    }

    @Transactional public boolean verify(String actor,String sessionId,String otp) {
        requireOperator(actor);
        boundary.lock();
        var bot=accountBot();
        if(bot==null)throw new IllegalStateException("Telegram Bot is not connected.");
        var pending=repo.jdbc().queryForList("""
                SELECT p.owner_id,p.chat_id,p.nonce_digest,p.otp_digest FROM telegram_pairing p
                JOIN authority_owner o ON o.id=p.owner_id
                WHERE p.bot_id=? AND o.actor=? AND p.session_digest=? AND p.expires_ms>?
                  AND p.chat_id IS NOT NULL AND p.attempts<5
                """,bot.id(),actor,AuthorityRepository.hash(sessionId),System.currentTimeMillis());
        if(pending.size()!=1)return false;
        var pair=pending.getFirst();
        String owner=(String)pair.get("owner_id");
        String expected=AuthorityRepository.hash(pair.get("nonce_digest")+"\n"+otp);
        if(otp==null || !otp.matches("[0-9]{6}") || !java.security.MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                ((String)pair.get("otp_digest")).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
            repo.jdbc().update("UPDATE telegram_pairing SET attempts=attempts+1 WHERE owner_id=?",owner);
            return false;
        }
        String chat=(String)pair.get("chat_id");
        if (!repo.jdbc().queryForList("""
                SELECT owner_id FROM question_telegram_binding
                WHERE owner_id<>? AND user_id=? AND chat_id=? AND enabled=TRUE
                """,owner,chat,chat).isEmpty()) throw new IllegalStateException("This chat is already linked to another Plane account.");
        repo.jdbc().update("DELETE FROM question_telegram_binding WHERE owner_id<>? AND user_id=? AND chat_id=? AND enabled=FALSE",owner,chat,chat);
        repo.jdbc().update("""
                INSERT INTO question_telegram_binding(owner_id,actor,user_id,chat_id,generation,enabled)
                VALUES(?,?,?,?,1,TRUE) ON CONFLICT(owner_id) DO UPDATE SET actor=excluded.actor,user_id=excluded.user_id,
                    chat_id=excluded.chat_id,generation=question_telegram_binding.generation+1,enabled=TRUE
                """,owner,actor,chat,chat);
        repo.jdbc().update("""
                INSERT INTO telegram_account(owner_id,bot_id,binding_generation,code_digest,expires_ms)
                VALUES(?,?,(SELECT generation FROM question_telegram_binding WHERE owner_id=?),NULL,0)
                ON CONFLICT(owner_id) DO UPDATE SET bot_id=excluded.bot_id,binding_generation=excluded.binding_generation,
                    code_digest=NULL,expires_ms=0
                """,owner,bot.id(),owner);
        repo.jdbc().update("DELETE FROM telegram_pairing WHERE owner_id=?",owner);
        invalidate(owner);
        return true;
    }

    private List<Binding> bindings(String where, Object... args) {
        var bot=accountBot();
        if(bot==null || !security.loginConfigured())return List.of();
        var parameters = new java.util.ArrayList<Object>();
        parameters.add(bot.id());
        parameters.addAll(List.of(args));
        return repo.jdbc().query("""
                SELECT b.owner_id,b.actor,b.chat_id,b.generation
                FROM question_telegram_binding b JOIN telegram_account a ON a.owner_id=b.owner_id
                  AND a.binding_generation=b.generation
                WHERE a.bot_id=? AND b.enabled=TRUE AND
                """+where, (row,n)->new Binding(row.getString(1),row.getString(2),row.getString(3),row.getLong(4)),parameters.toArray());
    }

    private Reply draft(Binding binding, long updateId, String instruction) {
        if (instruction.isBlank() || instruction.length()>8000 || instruction.indexOf(0)>=0)
            return new Reply(binding.chat(),"Enter a task instruction of up to 8000 characters.");
        String id = UUID.randomUUID().toString();
        repo.jdbc().update("""
                INSERT INTO telegram_task_draft VALUES(?,?,?,?,?,?) ON CONFLICT(owner_id) DO UPDATE SET
                    binding_generation=excluded.binding_generation,draft_id=excluded.draft_id,update_id=excluded.update_id,
                    instruction=excluded.instruction,expires_ms=excluded.expires_ms
                WHERE telegram_task_draft.update_id<excluded.update_id
                   OR telegram_task_draft.binding_generation<>excluded.binding_generation
                """,binding.owner(),binding.generation(),id,updateId,instruction,System.currentTimeMillis()+DRAFT_MS);
        var saved = repo.jdbc().queryForMap("SELECT draft_id,instruction FROM telegram_task_draft WHERE owner_id=?",binding.owner());
        return new Reply(binding.chat(),"Task draft:\n"+shortText((String)saved.get("instruction"),3200)
                +"\n\nSend /confirm within 15 minutes to create your latest draft.\n"
                +"To confirm this exact draft, send:\n/confirm "+saved.get("draft_id"));
    }

    private Reply confirm(Binding binding, String requestedId,long updateId) {
        var drafts=repo.jdbc().queryForList("""
                SELECT draft_id,instruction,update_id FROM telegram_task_draft
                WHERE owner_id=? AND binding_generation=? AND expires_ms>?
                """,binding.owner(),binding.generation(),System.currentTimeMillis());
        var unavailable=new Reply(binding.chat(),"No matching active draft. Send /task to create another.");
        if (drafts.isEmpty()) return unavailable;
        var draft=drafts.getFirst();
        String id=(String)draft.get("draft_id");
        if(requestedId==null ? ((Number)draft.get("update_id")).longValue()>=updateId : !id.equals(requestedId))
            return unavailable;
        var taskId = new TaskId("task-"+UUID.nameUUIDFromBytes((binding.actor()+"\n"+id).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        tasks.createIfAbsent(new CreateWorkTaskCommand(taskId,TaskType.EXTERNAL_WORK,WorkTaskService.USER_TASK,binding.actor(),
                java.util.Set.of("general-work"),"general-work",(String)draft.get("instruction"),TaskPriority.NORMAL,java.util.Set.of()));
        return new Reply(binding.chat(),"Task queued.\n"+taskLink(taskId.value()));
    }

    public void enqueue(WorkTask task, String attemptId, String summary) {
        var bot=accountBot();
        if (bot==null || !security.loginConfigured() || !WorkTaskService.direct(task)) return;
        String actor = WorkTaskService.USER_TASK.equals(task.subjectType()) ? task.subjectId() : repo.jdbc().queryForList(
                "SELECT actor FROM goal_draft WHERE id=?",String.class,task.subjectId()).stream().findFirst().orElse("");
        if (security.currentOperatorAuthority(actor).isEmpty()) return;
        for (var binding : bindings("b.actor=?",actor)) {
            repo.jdbc().update("""
                    INSERT INTO telegram_task_notice VALUES(?,?,?,?,?,?,'READY')
                    ON CONFLICT(bot_id,attempt_id) DO NOTHING
                    """,bot.id(),attemptId,binding.owner(),binding.generation(),task.id().value(),
                    "Task "+task.state().name().toLowerCase(java.util.Locale.ROOT)+
                    (summary==null || summary.isBlank() ? "" : "\n"+shortText(summary.strip(),500)));
        }
    }

    @Transactional public Notice nextNotice(String botId) {
        boundary.lock();
        var bot=accountBot();
        if(bot==null || !bot.id().equals(botId))return null;
        var rows = repo.jdbc().queryForList("""
                SELECT attempt_id,owner_id,binding_generation,task_id,summary FROM telegram_task_notice
                WHERE bot_id=? AND state='READY' ORDER BY attempt_id LIMIT 1
                """,botId);
        if (rows.isEmpty()) return null;
        var row = rows.getFirst();
        String id = (String)row.get("attempt_id");
        var current = bindings("b.owner_id=?",row.get("owner_id"));
        if (!security.loginConfigured() || current.size()!=1 || current.getFirst().generation()!=((Number)row.get("binding_generation")).longValue()
                || security.currentOperatorAuthority(current.getFirst().actor()).isEmpty()) {
            finishNotice(botId,id,"SKIPPED");
            return null;
        }
        finishNotice(botId,id,"SENDING");
        return new Notice(botId,id,current.getFirst().chat(),row.get("summary")+"\n"+taskLink((String)row.get("task_id")));
    }

    void finishNotice(String botId,String id,String state) {
        repo.jdbc().update("""
                UPDATE telegram_task_notice SET state=?,summary=CASE WHEN ?='SENDING' THEN summary ELSE '' END
                WHERE bot_id=? AND attempt_id=?
                """,state,state,botId,id);
    }

    void recoverNotices(String botId) {
        repo.jdbc().update("UPDATE telegram_task_notice SET state='UNKNOWN',summary='' WHERE bot_id=? AND state='SENDING'",botId);
    }

    private String taskLink(String id) {
        return planeUrl+"/ui/tasks?task="+id;
    }

    private static String shortText(String text,int max) {
        return text.codePointCount(0,text.length())<=max ? text : text.substring(0,text.offsetByCodePoints(0,max))+"…";
    }
}
