package me.asu.aidev.authority;

import java.util.*;
import me.asu.aidev.approval.application.ApprovalService;
import me.asu.aidev.approval.domain.ApprovalRequestId;
import me.asu.aidev.development.application.EngineeringGateService;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.fleet.application.FleetAdmissionBudgetService;
import me.asu.aidev.output.application.TaskOutputService;
import me.asu.aidev.output.jdbc.JdbcTaskOutputRepository;



import me.asu.aidev.work.domain.*;
import me.asu.aidev.worker.application.WorkerService;
import me.asu.aidev.worker.domain.WorkerId;
import me.asu.aidev.work.history.HistoricalPlans;
import me.asu.aidev.work.history.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Each adapter preserves the original application service's business authority. */
@Service
public class AuthorityActions implements AuthorityTargets {
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<PermissionActionPreparer> permissionPreparer;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<BusinessActionPermissions> businessPermissions;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.questions.PersonalQuestions> personalQuestions;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.questions.FormalQuestions> formalQuestions;
    private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.execution.guard.ExecutionGuard> executionGuard;
    private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.execution.guard.ExecutionLedger> executionLedger;
    @org.springframework.beans.factory.annotation.Autowired
    public void setExecutionGuard(org.springframework.beans.factory.ObjectProvider<me.asu.aidev.execution.guard.ExecutionGuard> guard,
            org.springframework.beans.factory.ObjectProvider<me.asu.aidev.execution.guard.ExecutionLedger> ledger) { this.executionGuard=guard;this.executionLedger=ledger; }
    private final JdbcTemplate jdbc;
    private final HistoricalPlans plans;
    private final ApprovalService approvals;
    private final EngineeringGateService gates;
    private final WorkerService workers;
    private final FleetAdmissionBudgetService fleet;
    private final TaskOutputService outputs;
    private final JdbcTaskOutputRepository outputRepo;
    private final AuthorityRepository repo;
    private final AuthorityAdmission admission;
    private final ManagedPlanAdmission coordinator;
    private final ExecutionAttemptRepository attempts;
    private org.springframework.beans.factory.ObjectProvider<AuthorityGrantService> grants;
    @org.springframework.beans.factory.annotation.Autowired
    public void setGrants(org.springframework.beans.factory.ObjectProvider<AuthorityGrantService> grants) { this.grants=grants; }
    private org.springframework.beans.factory.ObjectProvider<AuthorityBudgets> budgets;
    @org.springframework.beans.factory.annotation.Autowired
    public void setBudgets(org.springframework.beans.factory.ObjectProvider<AuthorityBudgets> budgets) { this.budgets=budgets; }
    private org.springframework.beans.factory.ObjectProvider<AuthorityTaskPolicy> taskPolicy;
    @org.springframework.beans.factory.annotation.Autowired
    public void setTaskPolicy(org.springframework.beans.factory.ObjectProvider<AuthorityTaskPolicy> policy) { this.taskPolicy=policy; }
    private me.asu.aidev.ai.application.AiProfileCatalog aiProfiles;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAiProfiles(me.asu.aidev.ai.application.AiProfileCatalog profiles) { this.aiProfiles=profiles; }
    public AuthorityActions(JdbcTemplate jdbc,HistoricalPlans plans,ApprovalService approvals,EngineeringGateService gates,
            WorkerService workers,FleetAdmissionBudgetService fleet,TaskOutputService outputs,JdbcTaskOutputRepository outputRepo,
            AuthorityRepository repo,AuthorityAdmission admission,ManagedPlanAdmission coordinator,
            ExecutionAttemptRepository attempts) {
        this.jdbc=jdbc;this.plans=plans;this.approvals=approvals;
        this.gates=gates;this.workers=workers;this.fleet=fleet;this.outputs=outputs;this.outputRepo=outputRepo;
        this.repo=repo;this.admission=admission;this.coordinator=coordinator;
        this.attempts=attempts;
    }
    private boolean stepAction(ActionScope rule) { return Set.of(ActionScope.Action.A01,ActionScope.Action.A02,ActionScope.Action.A03,ActionScope.Action.A04).contains(rule.action()); }
    private boolean planAction(ActionScope rule) {
        return switch(rule.action()) { case A11_APPROVE,A11_REJECT,A12_CREATE,A13,A14,A15,A18_BUDGET,A19_ANSWER -> false; default -> true; };
    }
    @Override public void validate(ActionScope rule) {
        if (rule.action().retiredPlanAction()) throw new IllegalArgumentException("Workflow action retired");
        if(stepAction(rule)!=(rule.step()!=null)) throw new IllegalArgumentException("Only A01-A04 require an exact Plan step");
        Set<String> allowed=new HashSet<>(Set.of("reason"));
        switch(rule.action()) {
            case A01 -> allowed.addAll(Set.of("scope","modelGrantId"));
            case A02 -> allowed.addAll(Set.of("profiles","catalogVersion","role"));
            case A03 -> allowed.addAll(Set.of("taskId","failureCategory","sideEffectsConfirmed","minimumIntervalSeconds"));
            case A04 -> allowed.add("warningConfirmed");
            case A06 -> allowed.add("targetStep");
            case A12_CREATE -> allowed.addAll(Set.of("reviewTaskId","targetPath","sourceHash"));
            case A12_EXECUTE -> allowed.addAll(Set.of("fileId","reviewTaskId","targetPath","sourceHash"));
            case A13 -> allowed.addAll(Set.of("maxParallelism","minimum","maximum","allowUnlimited","minimumIntervalSeconds"));
            case A18_BUDGET -> allowed.addAll(Set.of("dimension","loopId","amount","cumulativeCeiling"));
            case A19_ANSWER -> allowed.add("kind");
            default -> { }
        }
        if(!allowed.containsAll(rule.parameters().keySet())) throw new IllegalArgumentException("Unknown parameters cannot create action authority");
        if(rule.effect().equals("ALLOW")) {
            required(rule,"reason");
            List<String> mandatory=switch(rule.action()) {
                case A01 -> List.of("scope");
                case A02 -> List.of("profiles","catalogVersion","role");
                case A03 -> List.of("taskId","failureCategory","sideEffectsConfirmed");
                case A04 -> List.of("warningConfirmed");
                case A06 -> List.of("targetStep");
                case A12_CREATE -> List.of("reviewTaskId","targetPath","sourceHash");
                case A12_EXECUTE -> List.of("fileId","reviewTaskId","targetPath","sourceHash");
                case A13 -> List.of("maxParallelism","minimum","maximum","minimumIntervalSeconds");
                case A18_BUDGET -> List.of("dimension","amount","cumulativeCeiling");
                case A19_ANSWER -> List.of("kind");
                default -> List.of();
            };
            mandatory.forEach(field->required(rule,field));
        }
        if(rule.action()==ActionScope.Action.A13 && !rule.targetId().equals("GLOBAL")) throw new IllegalArgumentException("Fleet action must explicitly target GLOBAL");
        if(rule.action()==ActionScope.Action.A19_ANSWER && !"PROFESSIONAL".equals(rule.parameters().get("kind"))) throw new IllegalArgumentException("A19 is limited to professional question facts");
    }
    private String required(ActionScope rule,String field) {
        String value=rule.parameters().get(field);
        if(value==null || value.isBlank()) throw new IllegalArgumentException("Missing action parameter: "+field);
        return value;
    }
    @Override public String key(ActionScope rule) {
        return switch(rule.action()) {
            case A11_APPROVE,A11_REJECT -> "APPROVAL:"+approvals.find(new ApprovalRequestId(rule.targetId())).orElseThrow().sourceTaskId().value();
            case A12_CREATE -> publicationKey(rule.targetId(),required(rule,"targetPath"));
            case A12_EXECUTE -> {
                var publication=outputRepo.publication(rule.targetId()).orElseThrow(()->new IllegalArgumentException("Verified publication plan required"));
                yield publicationKey(publication.fileId(),publication.targetPath());
            }
            case A13 -> "GLOBAL:FLEET";
            case A18_BUDGET,A19_ANSWER -> { executionGuard.getObject().requirePolicyActor(rule.targetId());yield "PLAN:"+rule.targetId(); }
            case A14,A15 -> "WORKER:"+workers.get(new WorkerId(rule.targetId())).id().value();
            default -> {
                var plan=plans.get(rule.targetId());
                if(rule.step()!=null && rule.step()>=plan.spec().steps().size()) throw new IllegalArgumentException("Plan step not found");
                yield "PLAN:"+plan.id()+(rule.step()==null?"":":STEP:"+rule.step());
            }
        };
    }
    private String publicationKey(String file,String targetPath) {
        return outputs.publicationTarget(file,targetPath);
    }
    @Override public void admit(ActionScope rule) {
        if(planAction(rule)) admission.plan(rule.targetId());
        if(planAction(rule) && outputRepo.publication(rule.targetId()).isPresent()) {
            var publication=outputRepo.publication(rule.targetId()).orElseThrow();
            jdbc.update("INSERT INTO authority_publication_plan VALUES(?,?) ON CONFLICT(plan_id) DO NOTHING",
                    rule.targetId(),publicationKey(publication.fileId(),publication.targetPath()));
        }
    }
    @Override public long baseline(ActionScope rule) {
        if(rule.action()!=ActionScope.Action.A12_CREATE && rule.action()!=ActionScope.Action.A12_EXECUTE) return admission.baseline(rule);
        String target=key(rule);long count=0;
        for(var publication:jdbc.queryForList("SELECT plan_id,file_id,target_path FROM task_output_publication")) {
            if(!publicationKey(String.valueOf(publication.get("file_id")),String.valueOf(publication.get("target_path"))).equals(target)) continue;
            if(rule.action()==ActionScope.Action.A12_CREATE) count++;
            else count+=jdbc.queryForObject("SELECT COALESCE(SUM(attempt_no),0) FROM work_task WHERE subject_type='flexible-plan' AND subject_id=? AND skill_ref<>'workflow-stage-reviewer'",Long.class,publication.get("plan_id"));
        }
        return count;
    }
    private Map<String,Object> taskView(WorkTask task) {
        var row=new LinkedHashMap<String,Object>();
        row.put("id",task.id().value());row.put("state",task.state().name());row.put("version",task.version());
        row.put("nextAttempt",jdbc.queryForObject("SELECT attempt_no+1 FROM work_task WHERE id=?",Long.class,task.id().value()));
        row.put("instructionRevision",task.instructionRevision());row.put("instruction",task.instruction());row.put("skill",task.skillRef());
        attempts.findCompletionReport(task.id()).ifPresent(r->row.put("report",Map.of("verdict",r.verdict().name(),"summary",r.summary())));
        attempts.findCompletedInput(task.id()).ifPresent(r->row.put("resultRevision",Objects.toString(r.resultRevision(),"")));
        return row;
    }
    @Override public Map<String,Object> snapshot(ActionScope rule) {
        var row=new LinkedHashMap<String,Object>();row.put("target",key(rule));row.put("action",rule.action().name());
        if(planAction(rule)) {
            // Keep the existing secretary -> sorted tasks -> Plan order after the delegation lock.
            jdbc.update("UPDATE authority_lock SET version=version WHERE id=1");
            for(var task:plans.steps(rule.targetId()).stream().sorted(Comparator.comparing(t->t.id().value())).toList())
                jdbc.update("UPDATE work_task SET version=version WHERE id=?",task.id().value());
            jdbc.update("UPDATE flexible_workflow_plan SET version=version WHERE id=?",rule.targetId());
            var plan=plans.get(rule.targetId());
            row.put("state",plan.state().name());row.put("version",plan.version());row.put("spec",plan.spec());
            row.put("tasks",plans.steps(plan.id()).stream().map(this::taskView).toList());
            var archive=jdbc.queryForList("SELECT delete_after_epoch_ms FROM web_console_plan_archive WHERE plan_id=?",Long.class,plan.id());
            row.put("archived",!archive.isEmpty());
            row.put("deleteAfter",archive.isEmpty()||archive.getFirst()==null?"":java.time.Instant.ofEpochMilli(archive.getFirst()).toString());
            if(rule.step()!=null) row.put("rounds",plans.effectiveSteps(plan.id()).stream()
                    .filter(t->!t.skillRef().equals("workflow-stage-reviewer"))
                    .map(t->WorkflowTaskPosition.parse(plan,t.id())).filter(Optional::isPresent).map(Optional::get)
                    .filter(p->p.step()==rule.step()).map(WorkflowTaskPosition::round).distinct().count());
            if(outputRepo.publication(plan.id()).isPresent()) {
                row.put("publication",publicationView(plan.id()));

            }
        } else switch(rule.action()) {
            case A19_ANSWER -> {
                var policy=executionGuard.getObject().policyRow(rule.targetId());
                row.put("version",policy.get("revision"));row.put("policyDigest",policy.get("digest"));
                row.put("state",AuthorityRepository.flag(policy.get("revoked"))?"REVOKED":AuthorityRepository.flag(policy.get("paused"))?"PAUSED":"ACTIVE");
                row.put("questions",formalQuestions.getObject().list(rule.targetId()));
            }
            case A18_BUDGET -> {
                var policy=executionGuard.getObject().policyRow(rule.targetId());
                row.put("version",policy.get("revision"));row.put("policyDigest",policy.get("digest"));
                row.put("state",AuthorityRepository.flag(policy.get("revoked"))?"REVOKED":AuthorityRepository.flag(policy.get("paused"))?"PAUSED":"ACTIVE");
                row.put("budgets",executionLedger.getObject().snapshot(rule.targetId()));
            }
            case A11_APPROVE,A11_REJECT -> {
                jdbc.update("UPDATE approval_request SET status=status WHERE id=?",rule.targetId());
                var approval=approvals.find(new ApprovalRequestId(rule.targetId())).orElseThrow();
                var gate=gates.find(approval.sourceTaskId()).orElseThrow();
                row.put("state",approval.status().name());row.put("sourceTask",approval.sourceTaskId().value());
                row.put("resultRevision",approval.resultRevision());row.put("gate",gate.status().name());
                row.put("review",taskView(task(gate.reviewTaskId().value())));row.put("verification",taskView(task(gate.verificationTaskId().value())));
                row.put("source",taskView(task(approval.sourceTaskId().value())));
            }
            case A12_CREATE -> {
                row.putAll(fileView(rule.targetId(),required(rule,"reviewTaskId"),required(rule,"targetPath")));
            }
            case A13 -> {
                jdbc.update("UPDATE fleet_admission_budget SET max_parallelism=max_parallelism WHERE id='GLOBAL'");
                var current=fleet.snapshot();row.put("state","GLOBAL");row.put("maxParallelism",current.maxParallelism());
                row.put("activeLeases",current.activeLeases());row.put("updated",current.updatedAt().toString());
            }
            case A14,A15 -> {
                jdbc.update("UPDATE worker SET status=status WHERE id=?",rule.targetId());
                var worker=workers.get(new WorkerId(rule.targetId()));row.put("state",worker.status().name());
                row.put("activeLeases",worker.activeLeases());row.put("runtime",worker.runtimeType());
                row.put("registered",worker.registeredAt().toString());
            }
            default -> throw new IllegalArgumentException("Unsupported action target");
        }
        return row;
    }
    private WorkTask task(String id) {
        // Use the existing public task repository through a narrow helper, not an HTTP adapter.
        return taskRepository.find(new TaskId(id)).orElseThrow();
    }
    private me.asu.aidev.work.port.WorkTaskRepository taskRepository;
    @org.springframework.beans.factory.annotation.Autowired
    public void setTaskRepository(me.asu.aidev.work.port.WorkTaskRepository tasks) { this.taskRepository=tasks; }
    private Map<String,Object> fileView(String file,String review,String target) {
        var source=outputs.file(file);var bundle=outputRepo.find(source.attemptId()).orElseThrow();
        return Map.of("state",bundle.executionState(),"fileId",file,"sourceHash",source.file().sha256(),
                "attemptId",bundle.attemptId(),"repository",bundle.repositoryRef(),"targetPath",target,
                "reviewTaskId",review,"review",taskView(task(review)),"source",taskView(task(bundle.taskId())));
    }
    private Map<String,Object> publicationView(String plan) {
        var publication=outputRepo.publication(plan).orElseThrow();
        return fileView(publication.fileId(),publication.reviewTaskId(),publication.targetPath());
    }
    @Override public Object execute(ActionScope rule,String actor,String grant,long revision) {
        return execute(rule,actor,grant,revision,null);
    }
    public Object execute(ActionScope rule,String actor,String grant,long revision,String requestId) {
        return switch(rule.action()) {
            case TASK_CREATE,ISSUE_WRITE -> throw new IllegalArgumentException("Use the dedicated endpoint");
            case A19_ANSWER -> {
                if(requestId==null) throw new IllegalArgumentException("Formal selected answer request required");
                yield personalQuestions.getObject().applyAnswer(requestId,rule.targetId());
            }
            case A18_BUDGET -> {
                if(requestId==null) throw new IllegalArgumentException("Formal delegated increment request required");
                var question=personalQuestions.getObject().validateBudget(requestId,rule);
                var result=executionLedger.getObject().increment(new me.asu.aidev.execution.guard.GuardContract.Increment(requestId,rule.targetId(),
                    me.asu.aidev.execution.guard.GuardContract.Dimension.valueOf(required(rule,"dimension")),rule.parameters().get("loopId"),
                    Long.parseLong(required(rule,"amount")),Long.parseLong(required(rule,"cumulativeCeiling"))),actor);
                personalQuestions.getObject().budgetApplied(requestId,question);yield result;
            }
            case A14,A15 -> {
                if(jdbc.queryForObject("SELECT COUNT(*) FROM authority_identity WHERE worker_id=?",Long.class,rule.targetId())>0)
                    throw new IllegalArgumentException("A14/A15 affect ordinary Workers; delegate enablement uses its separate human control");
                if(rule.action()==ActionScope.Action.A14) workers.drain(new WorkerId(rule.targetId()));
                else {
                    if(workers.get(new WorkerId(rule.targetId())).activeLeases()!=0) throw new IllegalStateException("Finish active leases before delegated offline");
                    workers.offline(new WorkerId(rule.targetId()));
                }
                yield workers.get(new WorkerId(rule.targetId())).status().name();
            }
            case A13 -> {
                long interval=Long.parseLong(required(rule,"minimumIntervalSeconds"));
                if(interval<0 || interval>Integer.MAX_VALUE) throw new IllegalArgumentException("Bounded nonnegative Fleet interval required");
                var previous=jdbc.queryForList("SELECT created_ms FROM authority_audit WHERE target_key='GLOBAL:FLEET' AND event='ACTION_ADMITTED' AND detail LIKE 'A13;%' ORDER BY created_ms DESC LIMIT 1",Long.class);
                if(!previous.isEmpty() && System.currentTimeMillis()-previous.getFirst()<interval*1000L) throw new IllegalStateException("Configured Fleet change interval has not elapsed");
                int minimum=Integer.parseInt(required(rule,"minimum"));
                int maximum=Integer.parseInt(required(rule,"maximum"));
                int desired=Integer.parseInt(required(rule,"maxParallelism"));
                if(minimum<0 || maximum<minimum || maximum>65535 || desired<minimum || desired>maximum
                        || desired==0 && !rule.parameters().getOrDefault("allowUnlimited","false").equals("true"))
                    throw new IllegalArgumentException("Fleet change is outside the explicitly authorized interval; zero means unlimited");
                yield Integer.toString(fleet.updateMaxParallelism(desired,actor,required(rule,"reason")).maxParallelism());
            }
            case A11_APPROVE,A11_REJECT -> decideApproval(rule,actor,grant);
            default -> throw new IllegalArgumentException("Workflow action retired");
        };
    }
    private Object decideApproval(ActionScope rule,String actor,String grant) {
        var approval=approvals.find(new ApprovalRequestId(rule.targetId())).orElseThrow();
        var gate=gates.find(approval.sourceTaskId()).orElseThrow();
        if(gate.status()!=me.asu.aidev.development.domain.EngineeringGateStatus.PASSED
                || !gate.resultRevision().equals(approval.resultRevision())) throw new IllegalStateException("Current PASSED engineering evidence is required");
        var executors=new HashSet<>(jdbc.queryForList("SELECT DISTINCT worker_id FROM execution_attempt WHERE task_id=?",String.class,approval.sourceTaskId().value()));
        for(String review:List.of(gate.reviewTaskId().value(),gate.verificationTaskId().value()))
            if(jdbc.queryForList("SELECT DISTINCT worker_id FROM execution_attempt WHERE task_id=?",String.class,review).stream().anyMatch(executors::contains))
                throw new IllegalStateException("Execution and independent engineering review/verification share historical Worker participation; human handling required");
        String worker=repo.get(grant).workerId();
        var related=new LinkedHashSet<String>();
        var queue=new ArrayDeque<String>();
        queue.add(approval.sourceTaskId().value());queue.add(gate.reviewTaskId().value());queue.add(gate.verificationTaskId().value());
        while(!queue.isEmpty()) {
            String next=queue.removeFirst();
            if(!related.add(next)) continue;
            if(related.size()>10000) throw new IllegalStateException("Cannot bound the complete participation evidence; human handling required");
            queue.addAll(jdbc.queryForList("SELECT depends_on_task_id FROM work_task_dependency WHERE task_id=?",String.class,next));
        }
        for(String task:related) {
            Long participation=jdbc.queryForObject("SELECT COUNT(*) FROM execution_attempt WHERE task_id=? AND worker_id=?",Long.class,task,worker);
            if(participation!=null && participation>0) throw new IllegalStateException("Delegate participated in the result lineage and cannot decide this result");
        }
        String note="On behalf of "+repo.get(grant).owner()+"; grant "+grant+":"+repo.get(grant).revision()+"; "+required(rule,"reason");
        var decision=rule.action()==ActionScope.Action.A11_APPROVE?me.asu.aidev.approval.domain.ApprovalDecision.APPROVE:me.asu.aidev.approval.domain.ApprovalDecision.REJECT;
        return approvals.decide(new me.asu.aidev.approval.application.DecideApprovalCommand(new ApprovalRequestId(rule.targetId()),decision,actor,note)).status().name();
    }
}
