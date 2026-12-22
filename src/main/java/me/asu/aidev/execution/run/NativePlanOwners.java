package me.asu.aidev.execution.run;

import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.execution.guard.ExecutionGuard;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.work.history.*;
import me.asu.aidev.work.history.HistoricalPlans;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static me.asu.aidev.execution.guard.GuardContract.text;

/** Plan ownership is explicit. It does not create an execution policy or tool authority. */
@Service
public class NativePlanOwners {
    public static final String CAPABILITY="worker-loop-turn-v1";
    public record Bind(String requestId,String planId,long expectedPlanVersion) {}
    public record Basis(String ownerId,String planId,long sourceVersion,String sourceDigest,WorkTask task) {}
    private final AuthorityRepository repo;private final AuthorityBoundary boundary;private final AuthorityGrantService grants;
    private final HistoricalPlans plans;private final WorkTaskRepository tasks;private final ExecutionGuard guard;
    public NativePlanOwners(AuthorityRepository repo,AuthorityBoundary boundary,AuthorityGrantService grants,
            HistoricalPlans plans,WorkTaskRepository tasks,ExecutionGuard guard) {
        this.repo=repo;this.boundary=boundary;this.grants=grants;this.plans=plans;this.tasks=tasks;this.guard=guard;
    }
    public String currentOwner() {
        if(boundary.human()==null||boundary.delegated())throw new SecurityException("Authenticated human required");
        var rows=repo.jdbc().queryForList("SELECT id FROM authority_owner WHERE actor=?",String.class,boundary.human());
        if(rows.isEmpty())return grants.bind(boundary.human());
        if(rows.size()!=1)throw new SecurityException("Bind exactly one current Owner first");return rows.getFirst();
    }
    private String sourceDigest(String plan) {
        // Workflow-added execution slots do not change the initial source pin used by formal questions.
        var executions=repo.jdbc().queryForList("SELECT run_json FROM workflow_execution WHERE id=?",String.class,plan);
        if(!executions.isEmpty()) {
            var run=repo.decode(executions.getFirst(),Map.class);
            if(run.get("planSourceDigest") instanceof String digest)return digest;
        }
        // Hash persisted bytes; do not reserialize Java sets with a different JVM iteration order.
        return AuthorityRepository.hash(repo.jdbc().queryForObject("SELECT spec_json FROM flexible_workflow_plan WHERE id=?",String.class,plan));
    }
    public boolean bound(String plan) { return !repo.jdbc().queryForList("SELECT plan_id FROM plan_run_owner WHERE plan_id=?",String.class,plan).isEmpty(); }
    public Basis task(String taskId,boolean active) {
        var task=tasks.find(new TaskId(taskId)).orElseThrow();
        if(!task.subjectType().equals("flexible-plan")||guard.managed(taskId))throw new SecurityException("Exact native Plan task required");
        var plan=plans.find(task.subjectId()).orElseThrow();
        if(WorkflowTaskPosition.parse(plan,task.id()).isEmpty())throw new SecurityException("Task is not a real slot of this Plan");
        var rows=repo.jdbc().queryForList("SELECT * FROM plan_run_owner WHERE plan_id=?",plan.id());
        if(rows.size()!=1)throw new IllegalStateException("Explicit Plan run Owner binding required");var row=rows.getFirst();
        String owner=(String)row.get("owner_id");
        if(!repo.actor(owner).equals(plan.createdBy())||!sourceDigest(plan.id()).equals(row.get("source_digest")))throw new SecurityException("Plan scope or Owner changed");
        if(active&&plan.state()!=WorkflowPlan.State.CONFIRMED)throw new IllegalStateException("Plan is not confirmed for execution");
        return new Basis(owner,plan.id(),((Number)row.get("source_version")).longValue(),(String)row.get("source_digest"),task);
    }
    public String owner(String plan) {
        var rows=repo.jdbc().queryForList("SELECT owner_id FROM plan_run_owner WHERE plan_id=?",String.class,plan);
        if(rows.size()!=1)throw new SecurityException("Explicit Plan run Owner required");return rows.getFirst();
    }
    public List<Map<String,Object>> visiblePlans() {
        String owner=currentOwner();var result=new ArrayList<Map<String,Object>>();
        for(var row:repo.jdbc().queryForList("SELECT id FROM flexible_workflow_plan WHERE created_by=? ORDER BY created_at_epoch_ms DESC LIMIT 100",boundary.human())) {
            var plan=plans.find((String)row.get("id")).orElseThrow();
            result.add(describe(plan,owner));
        }return result;
    }
    public Map<String,Object> visiblePlan(String id) {
        String owner=currentOwner();text(id,128);
        var plan=plans.find(id).orElseThrow();
        if(!boundary.human().equals(plan.createdBy()))throw new SecurityException("Owned Plan required");
        return describe(plan,owner);
    }
    private Map<String,Object> describe(WorkflowPlan plan,String owner) {
        var item=new LinkedHashMap<String,Object>();item.put("id",plan.id());item.put("version",plan.version());item.put("state",plan.state());
        String title=plan.spec().goal().lines().findFirst().orElse(plan.id());
        item.put("title",title.substring(0,title.offsetByCodePoints(0,Math.min(160,title.codePointCount(0,title.length())))));item.put("bound",bound(plan.id()));item.put("ownerId",owner);return item;
    }
}
