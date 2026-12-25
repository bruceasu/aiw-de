package me.asu.aidev.execution.guard;

import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.port.*;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.execution.domain.TaskInput;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static me.asu.aidev.execution.guard.GuardContract.*;
import static me.asu.aidev.execution.guard.ExecutionLedger.number;

/** The platform linearization point. No external operation runs inside these database transactions. */
@Service
public class ExecutionGuard {
    @org.springframework.beans.factory.annotation.Autowired
    private me.asu.aidev.webconsole.security.WebConsoleSecurityService humanSecurity;
    private final AuthorityRepository repo; private final AuthorityBoundary boundary;
    private final ExecutionLedger ledger; private final WorkTaskRepository tasks;
    private final TaskDependencyRepository dependencies; private final ExecutionAttemptRepository attempts;
    public ExecutionGuard(AuthorityRepository repo,AuthorityBoundary boundary,ExecutionLedger ledger,
            WorkTaskRepository tasks,TaskDependencyRepository dependencies,ExecutionAttemptRepository attempts) {
        this.repo=repo;this.boundary=boundary;this.ledger=ledger;this.tasks=tasks;this.dependencies=dependencies;this.attempts=attempts;
    }
    public record TaskBasis(TaskId id,TaskType taskType,String instruction,int instructionRevision,String repositoryRef,
                            String baseRevision,Set<String> requiredCapabilities,String skillRef,String subjectType,String subjectId) {
        static TaskBasis of(WorkTask t) { return new TaskBasis(t.id(),t.type(),t.instruction(),t.instructionRevision(),t.repositoryRef(),t.baseRevision(),t.requiredCapabilities(),t.skillRef(),t.subjectType(),t.subjectId()); }
    }
    public record Snapshot(TaskBasis task,List<TaskInput> inputs,List<FrozenRef> references) {
        public Snapshot(WorkTask task,List<TaskInput> inputs,List<FrozenRef> references) { this(TaskBasis.of(task),inputs,references); }
    }
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.execution.application.TaskExecutionService> executionService;
    public record Context(String protocol,String instanceId,String taskId,String planId,String ownerId,
                          long grantRevision,String configurationDigest,String inputDigest,Snapshot snapshot,
                          Policy originalPolicy,Policy currentPolicy) {}
    public record Receipt(String protocol,String operationId,String state,boolean execute,String code) {}
    public boolean managed(String task) { return !repo.jdbc().queryForList("SELECT task_id FROM execution_context WHERE task_id=?",String.class,task).isEmpty(); }
    public boolean required(WorkTask task) {
        return task.requiredCapabilities().contains(CAPABILITY) || managed(task.id().value());
    }
    public void serializeCandidate(WorkTask task) {
        if(required(task)) boundary.lock();
    }
    public void beforeTaskCreation(me.asu.aidev.work.application.CreateWorkTaskCommand command) {
        if(!command.requiredCapabilities().contains(CAPABILITY)) return;
        boundary.lock();
        if(tasks.find(command.id()).isPresent()) return;
        var row=policyRow(command.id().value());
        if(!WorkTaskService.USER_TASK.equals(command.subjectType()) || !active(row)
                || AuthorityRepository.flag(row.get("paused")))
            throw new IllegalStateException("Active workspace task authorization required");
    }
    Map<String,Object> contextRow(String task) { return repo.jdbc().queryForMap("SELECT * FROM execution_context WHERE task_id=?",task); }
    public Map<String,Object> policyRow(String plan) { return repo.jdbc().queryForMap("SELECT * FROM execution_policy WHERE plan_id=?",plan); }
    Policy policy(Map<String,Object> row) { return repo.decode(String.valueOf(row.get("policy_json")),Policy.class); }
    public void owner(String owner) {
        if(boundary.human()==null || boundary.delegated() || !Objects.equals(repo.actor(owner),boundary.human()))
            throw new SecurityException("Current authenticated execution owner required");
    }
    @Transactional public void confirm(Policy input,Price price) {
        boundary.lock();
        owner(input.ownerId());
        if(input.commands().stream().anyMatch(command -> input.automaticCommands().contains(command.id())
                && ToolApprovals.containsCredentialArgument(command)))
            throw new IllegalArgumentException("Commands containing credential-like arguments cannot be preauthorized; use a protected credential source");
        if(input.revision()!=1 || input.expiresAt()<=System.currentTimeMillis())
            throw new IllegalArgumentException("Initial policy revision and future expiry required");
        String encoded=repo.encode(input);
        String digest=confirmedDigest(input,price);
        repo.jdbc().update("""
                INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,confirmed_by,confirmed_ms,price_unit)
                VALUES(?,?,?,?,?,?,?,?,?)
                """,input.planId(),input.ownerId(),input.revision(),digest,encoded,input.expiresAt(),boundary.human(),System.currentTimeMillis(),price==null?null:price.unit());
        ledger.rememberPrice(input.planId(),price);
        repo.audit("TASK:"+input.planId(),null,null,boundary.human(),"EXECUTION_POLICY_CONFIRMED",digest);
    }
    @Transactional public Object control(String plan,long revision,String action) {
        boundary.lock();var row=policyRow(plan);owner(String.valueOf(row.get("owner_id")));
        if(number(row,"revision")!=revision) throw new IllegalStateException("POLICY_REVISION_CHANGED");
        switch(action) {
            case "pause" -> repo.jdbc().update("UPDATE execution_policy SET paused=TRUE WHERE plan_id=?",plan);
            case "resume" -> repo.jdbc().update("UPDATE execution_policy SET paused=FALSE WHERE plan_id=? AND revoked=FALSE",plan);
            case "revoke" -> repo.jdbc().update("UPDATE execution_policy SET revoked=TRUE WHERE plan_id=? AND revoked=FALSE",plan);
            default -> throw new IllegalArgumentException("Unsupported execution control");
        }
        repo.audit("PLAN:"+plan,null,null,boundary.human(),"EXECUTION_POLICY_"+action.toUpperCase(Locale.ROOT),"revision="+revision);
        return Map.of("state",action);
    }
    @Transactional public void bind(String taskId,String configurationDigest,List<FrozenRef> references) {
        boundary.lock();
        GuardContract.hash(configurationDigest);
        if(references.size()>128 || references.stream().map(ref->ref.kind()+":"+ref.id()).distinct().count()!=references.size())
            throw new IllegalArgumentException("Invalid or duplicate fixed context");
        var row=policyRow(taskId);
        owner(String.valueOf(row.get("owner_id")));
        if(!active(row) || AuthorityRepository.flag(row.get("paused")))
            throw new IllegalStateException("Active workspace task authorization required");
        var id=new TaskId(taskId);
        if(!tasks.lock(id)) throw new IllegalStateException("Workspace task missing");
        var task=tasks.find(id).orElseThrow();
        if(!WorkTaskService.direct(task) || tasks.attemptNo(id)!=0
                || !Set.of(TaskState.BLOCKED,TaskState.READY).contains(task.state())
                || !task.requiredCapabilities().contains(CAPABILITY))
            throw new IllegalStateException("Unclaimed guard-capable workspace task required");
        var inputs=dependencies.findDependencies(id).stream()
                .map(parent->TaskLineage.current(repo.jdbc(),parent)).distinct().map(parent->attempts.findCompletedInput(parent)
                .orElseThrow(()->new IllegalStateException("Fixed upstream result not available"))).toList();
        String json=repo.encode(new Snapshot(task,inputs,references));
        repo.jdbc().update("""
                INSERT INTO execution_context(task_id,plan_id,config_digest,input_json,input_digest)
                VALUES(?,?,?,?,?)
                """,taskId,taskId,configurationDigest,json,AuthorityRepository.hash(json));
    }
    public Context context(String task) {
        var c=contextRow(task);var row=policyRow(String.valueOf(c.get("plan_id")));var p=policy(row);
        String json=String.valueOf(c.get("input_json"));
        if(!AuthorityRepository.hash(json).equals(c.get("input_digest"))) throw new IllegalStateException("FIXED_INPUT_CORRUPTED");
        return new Context(PROTOCOL,boundary.instance(),task,p.planId(),p.ownerId(),p.revision(),String.valueOf(c.get("config_digest")),
                String.valueOf(c.get("input_digest")),repo.decode(json,Snapshot.class),p,p);
    }
    private String confirmedDigest(Policy policy,Price price) {
        return AuthorityRepository.hash(repo.encode(Arrays.asList(policy,price)));
    }
    public boolean matchesOriginalPrice(String task,Price price) {
        var row=policyRow((String)contextRow(task).get("plan_id"));
        return row.get("digest").equals(confirmedDigest(policy(row),price));
    }
    public List<String> requiredTaskChecks(WorkTask task) {
        if (!WorkTaskService.direct(task) || !task.requiredCapabilities().contains(TaskChecks.CAPABILITY)) return List.of();
        var fixed = policy(policyRow(String.valueOf(contextRow(task.id().value()).get("plan_id"))));
        return fixed.commands().stream().map(Command::id).toList();
    }

    public void requireTaskCheckPasses(WorkTask task, String attempt) {
        var ids = requiredTaskChecks(task);
        var checks = TaskChecks.readTask(repo.jdbc(),task.id().value(),attempt,ids);
        if (ids.isEmpty() || checks.stream().anyMatch(check -> !"Check passed".equals(check.status())))
            throw new IllegalStateException("Required checks need passing command receipts from this attempt");
    }

    public String taskSuccessor(TaskId task) {
        var found = repo.jdbc().query("SELECT successor_task_id FROM execution_context WHERE task_id=?",
                (row,n) -> row.getString(1),task.value());
        return found.isEmpty() ? null : found.getFirst();
    }

    public boolean canClaim(String task) {
        if(!managed(task)) return false;
        boundary.lock();var c=contextRow(task);var row=policyRow(String.valueOf(c.get("plan_id")));
        return active(row) && !AuthorityRepository.flag(row.get("paused")) && !unknownTask(task)
                && unchanged(task,c);
    }
    private boolean unchanged(String id,Map<String,Object> c) {
        var frozen=repo.decode(String.valueOf(c.get("input_json")),Snapshot.class).task();var actual=tasks.find(new TaskId(id)).orElseThrow();
        return actual.instructionRevision()==frozen.instructionRevision() && actual.instruction().equals(frozen.instruction())
                && Objects.equals(actual.baseRevision(),frozen.baseRevision()) && Objects.equals(actual.repositoryRef(),frozen.repositoryRef())
                && actual.requiredCapabilities().equals(frozen.requiredCapabilities()) && Objects.equals(actual.skillRef(),frozen.skillRef());
    }
    /** Runs in the successful claim transaction, before its Lease becomes visible. */
    public void claimed(String task,Lease lease) {
        if(!managed(task)) return;
        if(!canClaim(task)) throw new IllegalStateException("GUARD_ADMISSION_BLOCKED");
        verifyLease(task,lease,false,true);
        ledger.claimed(task,lease.attemptId(),(String)contextRow(task).get("plan_id"));
    }
    public void starting(String task,Lease lease) {
        if(!managed(task)) {
            if(required(tasks.find(new TaskId(task)).orElseThrow())) throw new IllegalStateException("Guard policy and fixed context required before execution");
            return;
        }
        boundary.lock();var c=contextRow(task);var row=policyRow(String.valueOf(c.get("plan_id")));
        // A committed claim is in flight. Pausing only stops new claims.
        if(!active(row) || unknownTask(task) || !unchanged(task,c))
            throw new IllegalStateException("GUARD_EXECUTION_BLOCKED");
        verifyLease(task,lease,false,true);ledger.start(task,lease.attemptId());
    }
    public void serialize(String task) { if(managed(task)) boundary.lock(); }
    public void serializePlan(String plan) { boundary.lock(); }
    public void advanceAfterCommit(String plan) { boundary.completionScope(()->{ executionService.getObject().drainGuardedCompletions(plan);return null; }); }
    public void deferCompletion(String task,String attempt,me.asu.aidev.execution.domain.WorkspaceResult workspace,me.asu.aidev.execution.domain.CompletionReport report) {
        repo.jdbc().update("INSERT INTO execution_completion(attempt_id,task_id,workspace_json,report_json) VALUES(?,?,?,?) ON CONFLICT(attempt_id) DO NOTHING",attempt,task,workspace==null?null:repo.encode(workspace),report==null?null:repo.encode(report));
    }
    public void deferFailure(String task,String attempt,String reason) {
        repo.jdbc().update("INSERT INTO execution_completion(attempt_id,task_id,event_type,failure_reason) VALUES(?,?,'FAILED',?) ON CONFLICT(attempt_id) DO NOTHING",attempt,task,reason==null?null:reason.substring(0,Math.min(reason.length(),4096)));
    }
    public List<Map<String,Object>> completions(String plan) { return repo.jdbc().queryForList("SELECT c.* FROM execution_completion c JOIN execution_context x ON x.task_id=c.task_id WHERE x.plan_id=? AND c.applied=FALSE ORDER BY c.task_id",plan); }
    public void completionApplied(String attempt) { repo.jdbc().update("UPDATE execution_completion SET applied=TRUE WHERE attempt_id=? AND applied=FALSE",attempt); }
    public boolean latestAttempt(String task,String attempt) { return attempt.equals(repo.jdbc().queryForObject("SELECT id FROM execution_attempt WHERE task_id=? ORDER BY attempt_no DESC LIMIT 1",String.class,task)); }
    public <T> T decode(String json,Class<T> type) { return json==null?null:repo.decode(json,type); }
    private boolean active(Map<String,Object> row) { return !AuthorityRepository.flag(row.get("revoked")) && number(row,"expires_ms")>System.currentTimeMillis()
            && !humanSecurity.currentDelegationAuthority(repo.actor(String.valueOf(row.get("owner_id"))),"A05").isBlank(); }
    public void verifyLease(String task,Lease lease,boolean running,boolean live) {
        boundary.requireWorker(lease.workerId(),false);
        var rows=repo.jdbc().queryForList("""
                SELECT t.state,t.current_worker_id,t.lease_token,t.lease_expires_at_epoch_ms,a.id,a.state AS attempt_state,
                a.stop_requested_at_epoch_ms FROM work_task t JOIN execution_attempt a ON a.task_id=t.id
                WHERE t.id=? AND a.id=? AND a.worker_id=? AND a.lease_token=?
                """,task,lease.attemptId(),lease.workerId(),lease.leaseToken());
        if(rows.size()!=1) throw new SecurityException("Exact owned task/attempt/Lease required");var row=rows.getFirst();
        if(!Objects.equals(row.get("current_worker_id"),lease.workerId()) || !Objects.equals(row.get("lease_token"),lease.leaseToken())
                || live && number(row,"lease_expires_at_epoch_ms")<=System.currentTimeMillis()
                || running && (!"RUNNING".equals(row.get("state")) || !"RUNNING".equals(row.get("attempt_state")) || row.get("stop_requested_at_epoch_ms")!=null))
            throw new SecurityException("Current owned execution Lease required");
    }
    @Transactional public Context read(String task,Lease lease) { boundary.lock();verifyLease(task,lease,false,true);return context(task); }
    @Transactional public Receipt begin(String task,Begin input) {
        boundary.lock();if(!boundary.instance().equals(input.platformInstanceId())) throw new SecurityException("Platform instance mismatch");
        verifyLease(task,input.lease(),true,true);
        var previous=repo.jdbc().queryForList("SELECT * FROM execution_operation WHERE operation_id=?",input.operationId());
        String digest=AuthorityRepository.hash(repo.encode(input));
        if(!previous.isEmpty()) {
            var op=previous.getFirst();if(!Objects.equals(op.get("request_digest"),digest) || !Objects.equals(op.get("task_id"),task)) throw new IllegalStateException("OPERATION_ID_CONFLICT");
            return receipt(op,false,"QUERY_ORIGINAL_OUTCOME_ONLY");
        }
        var approvals=repo.jdbc().queryForList("SELECT state,start_digest,consumed_task_id FROM execution_tool_approval WHERE operation_id=?",input.operationId());
        if(!approvals.isEmpty()) {
            var approval=approvals.getFirst();
            if(!"CONSUMED".equals(approval.get("state")) || !digest.equals(approval.get("start_digest")) || !task.equals(approval.get("consumed_task_id")))
                throw new SecurityException("Exact atomic approval consumption required before start");
        }
        var c=contextRow(task);var row=policyRow(String.valueOf(c.get("plan_id")));var current=policy(row);
        if (approvals.isEmpty() && input.tool()==Tool.COMMAND
                && (!current.automaticCommands().contains(input.resource())
                    || AuthorityRepository.flag(row.get("paused"))
                    || !AuthorityRepository.hash(repo.encode(Map.of("commandId",input.resource()))).equals(input.parameterDigest())))
            throw new SecurityException("Direct task commands need explicit approval before start");
        boolean allowed=permits(task,input,c,row,current);
        if(input.tool()==Tool.SHELL) allowed=allowed && tasks.find(new TaskId(task)).orElseThrow().requiredCapabilities().contains(GuardContract.SHELL_CAPABILITY);
        if(input.tool()==Tool.COMMAND) allowed=allowed && current.commands().stream().anyMatch(cmd->cmd.id().equals(input.resource()));
        if(repo.jdbc().queryForObject("SELECT COUNT(*) FROM execution_meter WHERE attempt_id=? AND settled=FALSE",Long.class,input.lease().attemptId())!=1) allowed=false;
        repo.jdbc().update("""
                INSERT INTO execution_operation(operation_id,task_id,attempt_id,worker_id,lease_token,plan_id,request_digest,tool_id,repository_ref,resource,state,started_ms)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """,input.operationId(),task,input.lease().attemptId(),input.lease().workerId(),input.lease().leaseToken(),current.planId(),digest,input.tool().name(),input.repositoryRef(),input.resource(),allowed?"STARTED":"REJECTED",System.currentTimeMillis());
        return new Receipt(PROTOCOL,input.operationId(),allowed?"STARTED":"REJECTED",allowed,allowed?"AUTHORIZED_START":"SCOPE_OR_STATE_DENIED");
    }
    private boolean permits(String task,Begin input,Map<String,Object> context,Map<String,Object> row,Policy policy) {
        if(!active(row) || input.expectedGrantRevision()!=policy.revision() || uncertain(task,input.lease().attemptId())
                || !unchanged(task,context)) return false;
        String baseline=repo.decode(String.valueOf(context.get("input_json")),Snapshot.class).task().baseRevision();
        return policy.rules().stream().anyMatch(rule->rule.tool()==input.tool() && rule.repositoryRef().equals(input.repositoryRef())
                && (rule.baseRevision()==null || rule.baseRevision().equals(baseline))
                && (rule.pathPrefix().isEmpty() || rule.pathPrefix().equals(".") || input.resource().equals(rule.pathPrefix()) || input.resource().startsWith(rule.pathPrefix()+"/")));
    }
    /** Approval can only authorize an operation inside the fixed task scope. */
    void requireApprovalScope(String task,Begin input) {
        if(!boundary.instance().equals(input.platformInstanceId())) throw new SecurityException("Platform instance mismatch");
        verifyLease(task,input.lease(),true,true);
        var c=contextRow(task);var row=policyRow(String.valueOf(c.get("plan_id")));
        var current=policy(row);
        if(AuthorityRepository.flag(row.get("paused")) || !permits(task,input,c,row,current))
            throw new SecurityException("Approval cannot extend execution authority");
    }
    public boolean unknownTask(String task) { return repo.jdbc().queryForObject("SELECT COUNT(*) FROM execution_operation WHERE task_id=? AND state IN ('STARTED','UNKNOWN')",Long.class,task)>0; }
    private boolean uncertain(String task,String attempt) {
        return repo.jdbc().queryForObject("SELECT COUNT(*) FROM execution_operation WHERE task_id=? AND (state='UNKNOWN' OR (state='STARTED' AND attempt_id<>?))",Long.class,task,attempt)>0;
    }
    @Transactional public Receipt finish(String task,Finish input) {
        boundary.lock();var op=ownedOperation(task,input.lease(),input.operationId());String digest=AuthorityRepository.hash(repo.encode(input));
        if(!"STARTED".equals(op.get("state"))) {
            if(!Objects.equals(op.get("finish_digest"),digest)) throw new IllegalStateException("OPERATION_OUTCOME_CONFLICT");return receipt(op,false,"RECORDED");
        }
        repo.jdbc().update("UPDATE execution_operation SET state=?,finished_ms=?,finish_digest=?,result_digest=?,evidence_ref=? WHERE operation_id=? AND state='STARTED'",
                input.state(),System.currentTimeMillis(),digest,input.resultDigest(),input.evidenceRef(),input.operationId());
        if("MODEL".equals(op.get("tool_id"))) ledger.usage(input.lease().attemptId(),input.usage(),input.usage()==null || input.state().equals("UNKNOWN"));
        return new Receipt(PROTOCOL,input.operationId(),input.state(),false,"RECORDED");
    }
    private Map<String,Object> ownedOperation(String task,Lease lease,String operation) {
        var op=repo.jdbc().queryForMap("SELECT * FROM execution_operation WHERE operation_id=?",operation);
        if(!Objects.equals(op.get("task_id"),task) || !Objects.equals(op.get("attempt_id"),lease.attemptId())
                || !Objects.equals(op.get("worker_id"),lease.workerId()) || !Objects.equals(op.get("lease_token"),lease.leaseToken())) throw new SecurityException("Original operation owner required");
        return op;
    }
    @Transactional public Receipt query(String task,Lease lease,String operation) { return receipt(ownedOperation(task,lease,operation),false,"QUERY_ONLY"); }
    private Receipt receipt(Map<String,Object> op,boolean execute,String code) { return new Receipt(PROTOCOL,String.valueOf(op.get("operation_id")),String.valueOf(op.get("state")),execute,code); }
    @Transactional public Object reconcile(Reconcile input) {
        boundary.lock();var op=repo.jdbc().queryForMap("SELECT * FROM execution_operation WHERE operation_id=?",input.operationId());
        owner(String.valueOf(policyRow(String.valueOf(op.get("plan_id"))).get("owner_id")));
        String json=repo.encode(input);
        if("RECONCILED".equals(op.get("state"))) { if(!json.equals(op.get("reconciliation_json"))) throw new IllegalStateException("RECONCILIATION_CONFLICT");return receipt(op,false,"NO_AUTOMATIC_REPLAY"); }
        if(!Set.of("STARTED","UNKNOWN").contains(op.get("state"))) throw new IllegalStateException("Only unknown effects require reconciliation");
        if ("STARTED".equals(op.get("state")) && !awaitingStop((String)op.get("task_id"),(String)op.get("attempt_id")))
            throw new IllegalStateException("The original execution is active again");
        repo.jdbc().update("UPDATE execution_operation SET state='RECONCILED',reconciliation_json=?,finished_ms=? WHERE operation_id=?",json,System.currentTimeMillis(),input.operationId());
        repo.jdbc().update("UPDATE execution_meter SET time_unknown=TRUE WHERE attempt_id=? AND settled=FALSE",op.get("attempt_id"));
        repo.audit("PLAN:"+op.get("plan_id"),null,input.operationId(),boundary.human(),"EXECUTION_EFFECT_RECONCILED",AuthorityRepository.hash(json));
        return Map.of("state","RECONCILED","replay",false);
    }
    boolean resumable(String task,String attempt) {
        return repo.jdbc().queryForObject("""
                SELECT COUNT(*) FROM work_task_control_event
                 WHERE task_id=? AND attempt_id=? AND action='TASK_RESUME_ENABLED'
                """,Long.class,task,attempt)>0;
    }
    boolean awaitingStop(String task,String attempt) {
        return repo.jdbc().queryForObject("""
                SELECT COUNT(*) FROM work_task t JOIN execution_attempt a ON a.task_id=t.id AND a.lease_token=t.lease_token
                 WHERE t.id=? AND a.id=? AND t.state IN ('CLAIMED','RUNNING','YIELDING')
                   AND (t.lease_expires_at_epoch_ms<=? OR a.stop_requested_at_epoch_ms IS NOT NULL)
                """,Long.class,task,attempt,System.currentTimeMillis())==1;
    }

    /** Only the original attempt can renew. No claim, tool call or model request is repeated. */
    public boolean resumeExpired(String task,Lease lease,long now,long expires) {
        boundary.lock();
        if (!tasks.lock(new TaskId(task))) return false;
        verifyLease(task,lease,false,false);
        if (managed(task)) {
            var context=contextRow(task);
            if (!active(policyRow((String)context.get("plan_id"))) || !unchanged(task,context)) return false;
        }
        int renewed=repo.jdbc().update("""
                UPDATE work_task SET lease_heartbeat_at_epoch_ms=?,lease_expires_at_epoch_ms=?,
                       version=version+1,updated_at_epoch_ms=?
                 WHERE id=? AND state='RUNNING' AND subject_type='user-task' AND lease_expires_at_epoch_ms<=?
                   AND current_worker_id=? AND lease_token=?
                   AND EXISTS (SELECT 1 FROM execution_attempt a JOIN work_task_control_event c
                                 ON a.id=c.attempt_id AND c.task_id=a.task_id AND c.action='TASK_RESUME_ENABLED'
                                 JOIN worker w ON w.id=a.worker_id
                                WHERE a.task_id=work_task.id AND a.id=? AND a.lease_token=work_task.lease_token
                                  AND a.state='RUNNING' AND a.instruction_revision=work_task.instruction_revision
                                  AND a.stop_requested_at_epoch_ms IS NULL AND a.stop_acknowledged_at_epoch_ms IS NULL
                                  AND w.retired_at_epoch_ms IS NULL AND w.status<>'OFFLINE')
                   AND NOT EXISTS (SELECT 1 FROM execution_operation WHERE attempt_id=?
                                   AND (state='RECONCILED' OR (state='UNKNOWN' AND finished_ms IS NOT NULL)))
                """,now,expires,now,task,now,lease.workerId(),lease.leaseToken(),lease.attemptId(),lease.attemptId());
        if (renewed!=1) return false;
        // Only undo the lease scanner's provisional state. The original operation must still report its result.
        repo.jdbc().update("""
                UPDATE execution_operation SET state='STARTED' WHERE task_id=? AND attempt_id=? AND lease_token=?
                  AND state='UNKNOWN' AND finished_ms IS NULL AND finish_digest IS NULL AND reconciliation_json IS NULL
                """,task,lease.attemptId(),lease.leaseToken());
        return true;
    }

    /** Guarded lost leases remain occupied until the original attempt reconnects or quiescence is confirmed. */
    public boolean retainExpired(String task,String attempt) {
        if(!managed(task)) return false;boundary.lock();
        if (!awaitingStop(task,attempt)) return true;
        repo.jdbc().update("UPDATE execution_operation SET state='UNKNOWN' WHERE attempt_id=? AND state='STARTED'",attempt);
        // Only a started attempt can have unverified execution or model usage.
        repo.jdbc().update("UPDATE execution_meter SET usage_unknown=TRUE,time_unknown=TRUE WHERE attempt_id=? AND settled=FALSE AND started_ms IS NOT NULL",attempt);
        return true;
    }
    public void finishing(String task,Lease lease,boolean success) {
        if(!managed(task)) return;boundary.lock();
        if (success) {
            var frozen=contextRow(task);
            var current=policyRow(String.valueOf(frozen.get("plan_id")));
            if (!active(current) || !unchanged(task,frozen))
                throw new SecurityException("Current task authorization is required to accept delivery");
        }
        if(unknownTask(task)) throw new IllegalStateException("UNKNOWN_EFFECT_OR_IN_FLIGHT_OPERATION_RETAINS_RESOURCES");
        if(success && repo.jdbc().queryForObject("SELECT COUNT(*) FROM execution_delivery WHERE task_id=? AND attempt_id=?",Long.class,task,lease.attemptId())!=1)
            throw new IllegalStateException("Formal delivery with actual/unrun checks required");
        ledger.settle(lease.attemptId(),System.currentTimeMillis());
    }
    public void validateResult(String task,Lease lease,me.asu.aidev.execution.domain.WorkspaceResult result) {
        if(!managed(task)) return;
        var value=repo.jdbc().queryForObject("SELECT delivery_json FROM execution_delivery WHERE attempt_id=? AND task_id=?",String.class,lease.attemptId(),task);
        var delivery=repo.decode(value,Delivery.class);
        if(result==null){
            if(delivery.resultRevision()!=null||context(task).snapshot().task().baseRevision()!=null)throw new IllegalStateException("Expected Git delivery is missing");
            return; // A plain directory reports file metadata in its formal delivery and .ai handoff.
        }
        if(!Objects.equals(delivery.resultRevision(),result.resultRevision()) || !new HashSet<>(delivery.changes()).equals(new HashSet<>(result.changedFiles())))
            throw new IllegalStateException("Formal delivery and actual Git result differ");
    }
    public boolean completed(String task,Lease lease,me.asu.aidev.execution.domain.WorkspaceResult result,me.asu.aidev.execution.domain.CompletionReport report) {
        if(!managed(task)) return false;boundary.lock();
        if(repo.jdbc().queryForObject("SELECT COUNT(*) FROM execution_attempt WHERE id=? AND task_id=? AND worker_id=? AND lease_token=? AND state='COMPLETED'",Long.class,lease.attemptId(),task,lease.workerId(),lease.leaseToken())!=1) return false;
        var row=repo.jdbc().queryForMap("SELECT workspace_json,report_json FROM execution_completion WHERE attempt_id=? AND task_id=?",lease.attemptId(),task);
        if(!Objects.equals(result,decode((String)row.get("workspace_json"),me.asu.aidev.execution.domain.WorkspaceResult.class))
                || !Objects.equals(report,decode((String)row.get("report_json"),me.asu.aidev.execution.domain.CompletionReport.class))) throw new IllegalStateException("COMPLETION_RECEIPT_CONFLICT");
        return true;
    }
    @Transactional public Object delivery(String task,Lease lease,Delivery input) {
        boundary.lock();verifyLease(task,lease,true,true);var c=context(task);
        if(!Objects.equals(input.baseline(),c.snapshot().task().baseRevision()) || !input.sources().containsAll(c.snapshot().references())) throw new IllegalArgumentException("Delivery must identify fixed sources and baseline");
        if(input.resultRevision()!=null && !input.resultRevision().matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw new IllegalArgumentException("Immutable result revision required");
        String json=repo.encode(input);if(json.length()>65536) throw new IllegalArgumentException("Delivery exceeds limit");String digest=AuthorityRepository.hash(json);
        var previous=repo.jdbc().queryForList("SELECT digest FROM execution_delivery WHERE attempt_id=?",String.class,lease.attemptId());
        if(!previous.isEmpty()) { if(!previous.getFirst().equals(digest)) throw new IllegalStateException("DELIVERY_CONFLICT"); }
        else repo.jdbc().update("INSERT INTO execution_delivery VALUES(?,?,?,?,?)",task,lease.attemptId(),digest,json,System.currentTimeMillis());
        return Map.of("digest",digest,"state","RECORDED");
    }
}
