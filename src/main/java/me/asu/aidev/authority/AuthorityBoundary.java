package me.asu.aidev.authority;

import java.util.*;
import java.util.function.Supplier;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;

/** Server-owned serialization and authenticated execution context. Never callable by a private DB. */
@Component
public class AuthorityBoundary {
    private final AuthorityRepository repo;
    private final String boot=UUID.randomUUID().toString();
    private final ThreadLocal<Principal> current=new ThreadLocal<>();
    private final ThreadLocal<String> human=new ThreadLocal<>();
    private final ThreadLocal<String> worker=new ThreadLocal<>();
    private final ThreadLocal<Boolean> completion=new ThreadLocal<>();
    public record Principal(String owner,String worker,long generation,boolean enabled) {}
    public AuthorityBoundary(AuthorityRepository repo) { this.repo=repo; }
    public String boot() { return boot; }
    public void lock() { repo.jdbc().update("UPDATE authority_metadata SET human_auth_required=human_auth_required WHERE id=1"); }
    public void lockAgent(String id) {
        repo.jdbc().update("UPDATE authority_identity SET generation=generation WHERE worker_id=?",id);
    }
    public void requireCurrentAgent(Principal agent) {
        if(repo.jdbc().queryForObject("""
                SELECT COUNT(*) FROM authority_identity WHERE worker_id=? AND owner_id=? AND generation=? AND status<>'REVOKED'
                """,Long.class,agent.worker(),agent.owner(),agent.generation())!=1)
            throw new SecurityException("Secretary identity changed");
    }
    public boolean delegated() { return current.get()!=null; }
    public Principal principal() { return Objects.requireNonNull(current.get(),"Authenticated platform action context required"); }
    public Principal optionalPrincipal() { return current.get(); }
    public void human(String actor) { if(actor==null) human.remove();else human.set(actor); }
    public void workerIdentity(String id) {if(id==null)worker.remove();else worker.set(id);}
    public void requireWorker(String id,boolean required) {
        String current=worker.get();if(required&&current==null||current!=null&&!current.equals("*")&&!current.equals(id))throw new SecurityException("Worker credential does not match this Worker identity");
    }
    public String human() { return human.get(); }
    public <T> T as(Principal principal,Supplier<T> action) {
        var previous=current.get();current.set(principal);
        try { return action.get(); } finally { if(previous==null) current.remove();else current.set(previous); }
    }
    public boolean humanAuthRequired() { return Boolean.TRUE.equals(repo.jdbc().queryForObject("SELECT human_auth_required FROM authority_metadata WHERE id=1",Boolean.class)); }
    public String instance() {
        String currentId=repo.jdbc().queryForObject("SELECT instance_id FROM authority_metadata WHERE id=1",String.class);
        if(currentId!=null) return currentId;
        repo.jdbc().update("UPDATE authority_metadata SET instance_id=? WHERE id=1 AND instance_id IS NULL",UUID.randomUUID().toString());
        return repo.jdbc().queryForObject("SELECT instance_id FROM authority_metadata WHERE id=1",String.class);
    }
    public Principal authenticate(String worker,String credential) {
        if(worker==null || credential==null) throw new SecurityException("Dedicated Agent credential required");
        var rows=repo.jdbc().queryForList("SELECT owner_id,key_hash,generation,status FROM authority_identity WHERE worker_id=? AND status<>'REVOKED'",worker);
        if(rows.size()!=1 || !MessageDigest.isEqual(AuthorityRepository.hash(credential).getBytes(StandardCharsets.US_ASCII),
                String.valueOf(rows.getFirst().get("key_hash")).getBytes(StandardCharsets.US_ASCII)))
            throw new SecurityException("Invalid Agent identity");
        var row=rows.getFirst();
        return new Principal(String.valueOf(row.get("owner_id")),worker,((Number)row.get("generation")).longValue(),"ENABLED".equals(row.get("status")));
    }
    public boolean processBoot(String worker,String boot) {
        return boot!=null && repo.jdbc().queryForObject("SELECT COUNT(*) FROM authority_identity WHERE worker_id=? AND status<>'REVOKED' AND worker_boot=?",Long.class,worker,boot)==1;
    }
    public String agentApprovalState(String worker) {
        var states=repo.jdbc().queryForList("SELECT status FROM authority_identity WHERE worker_id=? AND status<>'REVOKED'",String.class,worker);
        return states.size()==1?approvalState(states.getFirst()):"UNKNOWN";
    }
    static String approvalState(String status) {
        return "ENABLED".equals(status) || "DISABLED".equals(status) ? "APPROVED" : status;
    }
    public void requireHumanMutation() {
        lock();
        if(!Boolean.TRUE.equals(completion.get()) && !delegated() && humanAuthRequired() && human()==null)
            throw new SecurityException("Current authenticated account required for administrative writes");
    }
    public void registered(String worker) {
        lock();
        if(repo.jdbc().queryForObject("SELECT COUNT(*) FROM authority_identity WHERE worker_id=?",Long.class,worker)>0)
            throw new SecurityException("Agent identity cannot register as a lease Worker");
    }
    public <T> T completionScope(Supplier<T> operation) {
        Boolean previous=completion.get();completion.set(true);
        try { return operation.get(); } finally { if(previous==null) completion.remove();else completion.set(previous); }
    }

}
