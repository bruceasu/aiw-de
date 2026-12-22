package me.asu.aidev.authority;

import java.util.*;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.work.port.WorkTaskRepository;
import me.asu.aidev.work.history.HistoricalPlans;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Existing bounded Plan coordination, requested by the independent private process. */
@Service
public class CoordinationService {
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<BusinessActionPermissions> businessPermissions;
    private final AuthorityRepository repo;private final AuthorityBoundary boundary;private final AuthorityGrantService grants;
    private final ActionAdmissionService receipts;private final ManagedPlanAdmission manager;private final HistoricalPlans plans;
    private final WorkTaskRepository tasks;private final ExecutionAttemptRepository attempts;
    private final WebConsoleSecurityService security;
    public CoordinationService(AuthorityRepository repo,AuthorityBoundary boundary,AuthorityGrantService grants,ActionAdmissionService receipts,
            ManagedPlanAdmission manager,HistoricalPlans plans,WorkTaskRepository tasks,
            ExecutionAttemptRepository attempts,WebConsoleSecurityService security) {
        this.repo=repo;this.boundary=boundary;this.grants=grants;this.receipts=receipts;this.manager=manager;this.plans=plans;
        this.tasks=tasks;this.attempts=attempts;this.security=security;
    }
    public record Advance(String requestId,String planId,long expectedVersion,String specDigest,long expectedTargetGeneration,long restrictionRevision,String sourceTask,String sourceAttempt) {}
    @Transactional public Map<String,Object> state(AuthorityBoundary.Principal principal,String plan) {
        boundary.lock();receipts.readable(principal,"PLAN:"+plan);var current=plans.get(plan);
        var sources=new ArrayList<Map<String,Object>>();
        for(var task:plans.steps(plan)) if(task.state()==TaskState.COMPLETED) {
            var input=attempts.findCompletedInput(task.id());var report=attempts.findCompletionReport(task.id());
            if(input.isPresent() && report.isPresent() && repo.jdbc().queryForObject("SELECT COUNT(*) FROM authority_coordination_source WHERE plan_id=? AND source_attempt=?",Long.class,plan,input.get().attemptId())==0)
                sources.add(Map.of("taskId",task.id().value(),"attemptId",input.get().attemptId(),"report",report.get()));
        }
        boolean active=plans.steps(plan).stream().anyMatch(task->!Set.of(TaskState.COMPLETED,TaskState.FAILED,TaskState.CANCELLED).contains(task.state()));
        if(active) sources.clear();
        else sources.sort(Comparator.comparingLong((Map<String,Object> row)->tasks.find(new TaskId(String.valueOf(row.get("taskId")))).orElseThrow().updatedAt().toEpochMilli()).reversed());
        if(sources.size()>1) sources.subList(1,sources.size()).clear();
        return Map.of("platformInstanceId",boundary.instance(),"planId",plan,"version",current.version(),"state",current.state().name(),
                "specDigest",AuthorityRepository.hash(repo.encode(current.spec())),"spec",current.spec(),"sources",sources,
                "generation",manager.generation("PLAN:"+plan),"restrictionRevision",manager.restriction("PLAN:"+plan),
                "tasks",plans.effectiveSteps(plan).stream().map(task -> Map.of("taskId",task.id().value(),"state",task.state().name())).toList());
    }
}
