package me.asu.aidev.authority;

import java.util.*;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthorityGrantService {
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final WebConsoleSecurityService security;
    public AuthorityGrantService(AuthorityRepository repo, AuthorityBoundary boundary, WebConsoleSecurityService security) {
        this.repo=repo;
        this.boundary=boundary;
        this.security=security;
    }

    public void human(String actor,String action) {
        if(security.currentDelegationAuthority(actor,action).isBlank())
            throw new SecurityException("Current authenticated human role required");
    }
    public void identityHuman(String actor) {
        if(security.currentDelegationAuthority(actor,"A05").isBlank()
                && security.currentDelegationAuthority(actor,"A11_APPROVE").isBlank()) throw new SecurityException("Current identified human role required");
    }
    public String configuredAdministratorActor() { return security.configuredAdministratorActor(); }
    public void owns(String owner,String actor) {
        if(!Objects.equals(repo.actor(owner),actor)) throw new SecurityException("Owner binding does not match the authenticated human");
    }
    @Transactional public String bind(String actor) {
        identityHuman(actor);
        boundary.lock();
        boundary.instance();
        for(int attempt=0;attempt<8;attempt++) {
            String id="o-"+UUID.randomUUID().toString().substring(0,8);
            repo.jdbc().update("INSERT INTO authority_owner VALUES(?,?) ON CONFLICT DO NOTHING",id,actor);
            var owners=repo.jdbc().queryForList("SELECT id FROM authority_owner WHERE actor=?",String.class,actor);
            if(!owners.isEmpty()) return owners.getFirst();
        }
        throw new IllegalStateException("Unable to allocate a unique owner identity");
    }

    @Transactional public void enabled(String worker,long generation,String workerBoot,boolean enabled,String actor) {
        identityHuman(actor);
        boundary.lock();
        boundary.lockAgent(worker);
        var identity=repo.jdbc().queryForMap("""
                SELECT owner_id,status,worker_boot FROM authority_identity WHERE worker_id=? AND status<>'REVOKED'
                """,worker);
        owns((String)identity.get("owner_id"),actor);
        if(!"APPROVED".equals(AuthorityBoundary.approvalState((String)identity.get("status")))) throw new IllegalStateException("Approve the Secretary pairing first");
        if(enabled && !Objects.equals(identity.get("worker_boot"),workerBoot))
            throw new IllegalStateException("Secretary process changed; refresh the pairing");
        if(repo.jdbc().update("""
                UPDATE authority_identity SET status=?,generation=generation+1,changed_by=?,changed_ms=?
                 WHERE worker_id=? AND generation=?
                """,enabled?"ENABLED":"DISABLED",actor,System.currentTimeMillis(),worker,generation)!=1)
            throw new IllegalStateException("Secretary pairing changed; refresh first");
        repo.audit("AGENT:"+worker,null,null,actor,enabled?"AGENT_ENABLED":"AGENT_DISABLED","Secretary access changed");
    }

    public String enabledActor(AuthorityBoundary.Principal principal) {
        String actor=repo.actor(principal.owner());
        identityHuman(actor);
        if(!principal.enabled() || repo.jdbc().queryForObject("""
                SELECT COUNT(*) FROM authority_identity
                 WHERE owner_id=? AND worker_id=? AND status='ENABLED'
                   AND generation=?
                """,Long.class,principal.owner(),principal.worker(),principal.generation())!=1)
            throw new SecurityException("Current enabled Secretary identity required");
        return actor;
    }

    @Transactional public Map<String,Object> session(AuthorityBoundary.Principal principal,String boot) {
        if(boot==null || !UUID.fromString(boot).toString().equals(boot))
            throw new IllegalArgumentException("Fresh canonical process UUID required");
        boundary.lockAgent(principal.worker());
        boundary.requireCurrentAgent(principal);
        var identity=repo.jdbc().queryForMap("""
                SELECT worker_boot,status FROM authority_identity WHERE worker_id=?
                """,principal.worker());
        identityHuman(repo.actor(principal.owner()));
        if(!boot.equals(identity.get("worker_boot")))
            repo.jdbc().update("UPDATE authority_identity SET worker_boot=?,generation=generation+1 WHERE worker_id=?",boot,principal.worker());
        boolean enabled="ENABLED".equals(identity.get("status"));
        return Map.of("ownerId",principal.owner(),"agentId",principal.worker(),"agentBoot",boot,
                "state",enabled?"ENABLED":"DISABLED_UNTIL_HUMAN_ENABLE");
    }
}
