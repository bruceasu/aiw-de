package me.asu.aidev.approval.telegram;

import java.io.IOException;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.modelauth.CredentialVault;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TelegramSettings {
    private static final String TOKEN_SCOPE="telegram:bot-token";
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final CredentialVault vault;
    private final String base;
    private final String bootstrapToken;
    private final State fallback;
    private volatile State state;

    record Bot(String id,TelegramBotApiClient client,boolean accounts) {}
    record State(boolean enabled,boolean hasToken,Bot active) {}

    TelegramSettings(AuthorityRepository repo,AuthorityBoundary boundary,CredentialVault vault,
                     @Value("${aiwde.approval.telegram.api-base:https://api.telegram.org}") String base,
                     @Value("${aiwde.approval.telegram.token:}") String legacyToken,
                     @Value("${aiwde.questions.telegram.enabled:true}") boolean accounts,
                     @Value("${aiwde.approval.telegram.enabled:true}") boolean approvals) {
        this.repo=repo;
        this.boundary=boundary;
        this.vault=vault;
        this.base=base;
        bootstrapToken=legacyToken.strip();
        fallback=state(accounts||approvals,bootstrapToken,accounts);
        state=fallback;
    }

    State state() {return state;}

    void load() {
        var rows=repo.jdbc().queryForList("SELECT enabled,token_cipher FROM telegram_bot_settings WHERE id=1");
        if(rows.isEmpty()){state=fallback;return;}
        var row=rows.getFirst();
        var cipher=(String)row.get("token_cipher");
        boolean enabled=AuthorityRepository.flag(row.get("enabled"));
        if(cipher==null || !enabled){state=new State(enabled,cipher!=null,null);return;}
        try {state=state(true,vault.open(TOKEN_SCOPE,cipher),true);}
        catch(IllegalStateException unavailable){state=new State(true,true,null);}
    }

    String validateToken(String token) throws IOException,InterruptedException {
        if(token==null || !token.matches("[0-9]{4,20}:[A-Za-z0-9_-]{20,100}"))
            throw new IllegalArgumentException("Enter the BotFather token.");
        String name=new TelegramBotApiClient(base,token).username();
        if(!name.matches("[A-Za-z0-9_]{5,32}"))throw new IOException("Bot identity unavailable");
        return name;
    }

    @Transactional
    public void save(boolean enabled,String replacement) {
        boundary.lock();
        var rows=repo.jdbc().queryForList("SELECT token_cipher FROM telegram_bot_settings WHERE id=1");
        String stored=rows.isEmpty()?null:(String)rows.getFirst().get("token_cipher");
        if(replacement!=null && !replacement.isBlank()) {
            stored=vault.seal(TOKEN_SCOPE,replacement);
            String nextId=AuthorityRepository.hash(replacement);
            repo.jdbc().update("DELETE FROM telegram_pairing WHERE bot_id<>?",nextId);
            repo.jdbc().update("UPDATE telegram_account SET binding_generation=NULL,code_digest=NULL WHERE bot_id<>?",nextId);
            repo.jdbc().update("UPDATE telegram_task_notice SET state='SKIPPED',summary='' WHERE bot_id<>? AND state='READY'",nextId);
        } else if(rows.isEmpty() && enabled && !bootstrapToken.isBlank()) {
            stored=vault.seal(TOKEN_SCOPE,bootstrapToken);
        }
        if(enabled && stored==null)throw new IllegalArgumentException("Save a Bot token first.");
        repo.jdbc().update("""
                INSERT INTO telegram_bot_settings(id,enabled,token_cipher) VALUES(1,?,?)
                ON CONFLICT(id) DO UPDATE SET enabled=excluded.enabled,token_cipher=excluded.token_cipher
                """,enabled,stored);
    }

    private State state(boolean enabled,String token,boolean accounts) {
        boolean present=!token.isBlank();
        return new State(enabled&&present,present,enabled&&present?
                new Bot(AuthorityRepository.hash(token),new TelegramBotApiClient(base,token),accounts):null);
    }
}
