package me.asu.aidev.approval.telegram;

import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import com.fasterxml.jackson.databind.JsonNode;
import me.asu.aidev.authority.*;
import me.asu.aidev.questions.TelegramQuestions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One configured bot receiver. Persist a minimal inbox before acknowledging the Telegram offset. */
@Component
public class QuestionTelegramTransport implements SmartLifecycle {
    private final AuthorityRepository repo;private final AuthorityBoundary boundary;private final TelegramQuestions questions;
    private final TelegramAccount accounts;
    private final TelegramSettings settings;
    private final ObjectProvider<TelegramApprovalAdapter> legacy;
    private final TransactionTemplate tx;
    private final int pollTimeout;
    private final long backoff;
    private final AtomicBoolean running=new AtomicBoolean();
    private volatile String readyBot;
    private Thread poller;

    public QuestionTelegramTransport(AuthorityRepository repo,AuthorityBoundary boundary,TelegramQuestions questions,
            TelegramAccount accounts,TelegramSettings settings,ObjectProvider<TelegramApprovalAdapter> legacy,
            PlatformTransactionManager manager,
            @Value("${aiwde.approval.telegram.poll-timeout-seconds:30}") int pollTimeout,
            @Value("${aiwde.approval.telegram.backoff-ms:1000}") long backoff) {
        this.repo=repo;this.boundary=boundary;this.questions=questions;this.accounts=accounts;
        this.settings=settings;this.legacy=legacy;this.tx=new TransactionTemplate(manager);
        this.pollTimeout=Math.max(1,Math.min(5,pollTimeout));this.backoff=Math.max(50,backoff);
    }

    private boolean current(String bot) {
        var active=settings.state().active();
        return running.get() && active!=null && bot.equals(active.id());
    }

    private long offset(String bot) {
        return repo.jdbc().queryForObject("SELECT next_offset FROM question_telegram_poll WHERE bot_id=?",Long.class,bot);
    }

    private void accept(String bot,JsonNode update) {
        long id=update.path("update_id").asLong(-1);if(id<0) throw new IllegalArgumentException("Telegram update identity required");
        var command=accounts.project(update,bot);
        var payload=command.isEmpty()?questions.project(update):command;
        tx.executeWithoutResult(s->{boundary.lock();repo.jdbc().update("INSERT INTO question_telegram_update VALUES(?,?,?,'READY') ON CONFLICT(bot_id,update_id) DO NOTHING",bot,id,repo.encode(payload));
            repo.jdbc().update("UPDATE question_telegram_poll SET next_offset=CASE WHEN next_offset<? THEN ? ELSE next_offset END WHERE bot_id=?",id+1,id+1,bot);});
    }
    @Scheduled(fixedDelayString="${aiwde.questions.telegram.dispatch-ms:2000}") public void dispatch() {
        var configured=settings.state().active();
        if(configured==null || !configured.id().equals(readyBot))return;
        String bot=configured.id();
        var client=configured.client();
        for(var r:repo.jdbc().queryForList("SELECT update_id,payload_json FROM question_telegram_update WHERE bot_id=? AND state='READY' ORDER BY update_id LIMIT 64",bot)) {
            if(!current(bot))return;
            String outcome="APPLIED";long id=((Number)r.get("update_id")).longValue();
            try {
                @SuppressWarnings("unchecked") var p=(Map<String,Object>)repo.decode(String.valueOf(r.get("payload_json")),Map.class);
                if("QUESTION".equals(p.get("kind"))) {
                    if(p.get("imageFile") instanceof String file) {
                        questions.checkImageSource(p);
                        questions.receive(id,p,List.of(client.readImage(file)));
                    } else questions.receive(id,p);
                }
                else if("ACCOUNT_LINK".equals(p.get("kind")) || "ACCOUNT_COMMAND".equals(p.get("kind"))) {
                    var reply=accounts.receive(bot,id,p);
                    if(reply!=null && current(bot))client.sendText(reply.chat(),reply.text());
                }
                else if("LEGACY".equals(p.get("kind"))) {var adapter=legacy.getIfAvailable();if(adapter!=null) adapter.handleRecordedCallback(client,repo.encode(p.get("callback")));}
            }catch(InterruptedException interrupted){Thread.currentThread().interrupt();return;}
            catch(java.io.IOException|RuntimeException error) {outcome="REJECTED";}
            repo.jdbc().update("UPDATE question_telegram_update SET state=?,payload_json='{}' WHERE bot_id=? AND update_id=? AND state='READY'",outcome,bot,id);
        }
        for(String id:repo.jdbc().queryForList("SELECT id FROM question_telegram_outbox WHERE state='READY' ORDER BY expires_ms LIMIT 16",String.class)) {
            if(!current(bot))return;
            TelegramQuestions.Send send;
            try {send=questions.prepare(id);}catch(RuntimeException error) {continue;}
            if(send==null) continue;
            try {questions.sent(id,client.sendQuestion(send.chatId(),send.text(),send.options(),send.nonce()));}
            catch(Exception error) {questions.unknown(id);if(error instanceof InterruptedException) Thread.currentThread().interrupt();}
        }
        for(int i=0;i<16 && current(bot) && !Thread.currentThread().isInterrupted();i++) {
            var notice=accounts.nextNotice(bot);
            if(notice==null)break;
            try {
                client.sendText(notice.chat(),notice.text());
                accounts.finishNotice(notice.botId(),notice.attemptId(),"DELIVERED");
            } catch(java.io.IOException|InterruptedException error) {
                accounts.finishNotice(notice.botId(),notice.attemptId(),"UNKNOWN");
                if(error instanceof InterruptedException)Thread.currentThread().interrupt();
            }
        }
    }
    @Override public void start() {
        if(!running.compareAndSet(false,true))return;
        settings.load();
        poller=Thread.ofVirtual().name("aiw-telegram").start(this::poll);
    }

    private void poll() {
        while(running.get()) {
            var selected=settings.state().active();
            try {
                if(selected==null){Thread.sleep(250);continue;}
                var bot=selected.id();
                var path=Path.of(System.getProperty("java.io.tmpdir"),"aiw-telegram-"+bot+".lock");
                try(var channel=FileChannel.open(path,StandardOpenOption.CREATE,StandardOpenOption.WRITE);
                    var lock=channel.tryLock()) {
                    if(lock==null){Thread.sleep(backoff);continue;}
                    tx.executeWithoutResult(s->{
                        boundary.lock();
                        repo.jdbc().update("INSERT INTO question_telegram_poll VALUES(?,0) ON CONFLICT(bot_id) DO NOTHING",bot);
                    });
                    questions.recoverSending();
                    accounts.recoverNotices(bot);
                    readyBot=bot;
                    while(current(bot)) {
                        for(JsonNode update:selected.client().getUpdates(offset(bot),pollTimeout).path("result")) {
                            if(!current(bot))break;
                            accept(bot,update);
                        }
                    }
                }finally{readyBot=null;}
            }catch(InterruptedException interrupted){Thread.currentThread().interrupt();return;}
            catch(Exception unavailable) {
                try {Thread.sleep(backoff);}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();return;}
            }
        }
    }
    @Override public void stop() {running.set(false);if(poller!=null)poller.interrupt();}
    @Override public boolean isRunning() {return running.get();}
    @Override public boolean isAutoStartup() {return true;}
    @Override public int getPhase() {return Integer.MAX_VALUE-101;}
}
