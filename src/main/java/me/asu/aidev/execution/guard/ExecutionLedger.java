package me.asu.aidev.execution.guard;

import java.math.BigInteger;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import me.asu.aidev.authority.AuthorityRepository;
import org.springframework.stereotype.Component;
import static me.asu.aidev.execution.guard.GuardContract.*;

/** Records cumulative usage and known costs for each guarded attempt. */
@Component
public class ExecutionLedger {
    private final AuthorityRepository repo;
    private final Map<String,Price> prices = new ConcurrentHashMap<>();

    public ExecutionLedger(AuthorityRepository repo) { this.repo=repo; }

    void rememberPrice(String plan,Price price) {
        if(price==null) return;
        if(!TransactionSynchronizationManager.isSynchronizationActive()) {
            prices.put(plan,price);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                prices.put(plan,price);
            }
        });
    }
    void claimed(String task,String attempt,String plan) {
        repo.jdbc().update("""
                INSERT INTO execution_meter(attempt_id,task_id,plan_id) VALUES(?,?,?)
                ON CONFLICT(attempt_id) DO NOTHING
                """,attempt,task,plan);
    }

    void start(String task,String attempt) {
        if(repo.jdbc().update("UPDATE execution_meter SET started_ms=? WHERE attempt_id=? AND task_id=? AND started_ms IS NULL AND settled=FALSE",
                System.currentTimeMillis(),attempt,task)!=1) throw new IllegalStateException("Exact unstarted attempt required");
    }
    /** Usage is the attempt's cumulative vector, never a delta inferred from retries. */
    void usage(String attempt,Usage usage,boolean unknown) {
        var meter=repo.jdbc().queryForMap("SELECT * FROM execution_meter WHERE attempt_id=?",attempt);
        if(AuthorityRepository.flag(meter.get("settled"))) throw new IllegalStateException("Meter already settled");
        boolean invalid=usage!=null && (usage.inputTokens()<number(meter,"input_tokens") || usage.cachedTokens()<number(meter,"cached_tokens") || usage.outputTokens()<number(meter,"output_tokens"));
        if(unknown || invalid) repo.jdbc().update("UPDATE execution_meter SET usage_unknown=TRUE WHERE attempt_id=?",attempt);
        else if(usage!=null) repo.jdbc().update("UPDATE execution_meter SET input_tokens=?,cached_tokens=?,output_tokens=? WHERE attempt_id=?",
                usage.inputTokens(),usage.cachedTokens(),usage.outputTokens(),attempt);
    }
    void settle(String attempt,long finishedMs) {
        var rows=repo.jdbc().queryForList("SELECT * FROM execution_meter WHERE attempt_id=?",attempt);
        if(rows.isEmpty()) return;var meter=rows.getFirst();if(AuthorityRepository.flag(meter.get("settled"))) return;
        if(repo.jdbc().queryForObject("SELECT COUNT(*) FROM execution_operation WHERE attempt_id=? AND state IN ('STARTED','UNKNOWN')",Long.class,attempt)>0)
            throw new IllegalStateException("UNKNOWN_OPERATION_REQUIRES_RECONCILIATION_AND_QUIESCENCE");
        Long elapsed=AuthorityRepository.flag(meter.get("time_unknown"))?null:meter.get("started_ms")==null?0L:Math.max(0,finishedMs-number(meter,"started_ms"));
        var price=prices.get(meter.get("plan_id"));
        boolean unknown=AuthorityRepository.flag(meter.get("usage_unknown"));
        Long cost=null;
        if(meter.get("started_ms")==null) cost=0L;
        else if(!unknown && price!=null) cost=cost(price,new Usage(number(meter,"input_tokens"),number(meter,"cached_tokens"),number(meter,"output_tokens")));
        repo.jdbc().update("UPDATE execution_meter SET settled=TRUE,elapsed_ms=?,cost_micros=? WHERE attempt_id=?",elapsed,cost,attempt);
    }

    private Long cost(Price p,Usage u) {
        var amount=BigInteger.valueOf(u.inputTokens()-u.cachedTokens()).multiply(BigInteger.valueOf(p.inputPerMillion()))
                .add(BigInteger.valueOf(u.cachedTokens()).multiply(BigInteger.valueOf(p.cachedPerMillion())))
                .add(BigInteger.valueOf(u.outputTokens()).multiply(BigInteger.valueOf(p.outputPerMillion())))
                .add(BigInteger.valueOf(999_999)).divide(BigInteger.valueOf(1_000_000));
        return amount.bitLength() > 63 ? null : amount.longValue();
    }
    static long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
}
