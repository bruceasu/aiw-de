package me.asu.aidev.goal.application;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import me.asu.aidev.execution.config.AgentFactorySettings.RuntimeProfile;
import me.asu.aidev.execution.config.FactoryTaskProfiles;
import me.asu.aidev.execution.guard.GuardContract;
import me.asu.aidev.execution.guard.TaskLineage;
import me.asu.aidev.execution.pricing.ModelUsageView;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.questions.QuestionContract;
import me.asu.aidev.work.domain.CapabilitySetCodec;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.worker.domain.Worker;
import me.asu.aidev.workflow.application.WorkflowRuns;

/** A read-only comparison of the next round of work. No claims, changes to assignments or budget reservations. */
public record BusinessAssignments(long observedMs,int total,int ready,int queued,int working,String first,
                                  boolean stale,List<Line> items,boolean more,List<HiringGap> hiringGaps) {
    private static final int PAGE_SIZE=6;

    public record Job(String goalId,String clientAlias,String title,long version,String deliveryDate,String zone) {
        Instant deadline() {
            return deliveryDate==null?Instant.MAX:LocalDate.parse(deliveryDate).plusDays(1).atStartOfDay(ZoneId.of(zone)).toInstant();
        }
    }
    public record Budget(String unit,String attempt,String remaining,boolean uncertain) {}
    public record Usage(Map<String,String> estimates,int missing) {}
    public record GapSource(String goalId,long agreementVersion,String executionId,String taskId) {}
    public record HiringGap(List<String> capabilities,int orders,List<GapSource> sources) {}
    public record Blockage(String category,String responsible,String evidence,String recordId,String taskId,
                           List<String> requiredCapabilities,Integer availableSlots) {}
    public record Line(Job item,String executionId,String member,int pending,Job prerequisite,Job urgentFor,
                       Integer matches,Budget budget,Usage usage,String reason,String worker,String behind,String previous,Blockage blockage) {}

    private record Task(String id,String state,String memberId,String member,boolean accepting,Set<String> required,
                        RuntimeProfile profile,String policyHold,Budget budget,String approvalId,
                        String questionId,boolean authorizationQuestion) {}
    private record Candidate(Job job,String run,Task task,Set<String> pending,List<Worker> matches,String hold) {}
    private record Pick(String reason,String worker,String behind) {}

    static BusinessAssignments plan(GoalBusiness.Active active,GoalRepository goals,ModelUsageView usage,
                                    List<Worker> online,Integer slots,String first,int page) {
        var tasks=new HashMap<String,List<Task>>();
        var busy=new HashSet<String>();
        readTasks(active,goals,tasks,busy);
        var dependencies=dependencies(goals,active.actor());
        var workers=online.stream().sorted(Comparator.comparing(w->w.id().value())).toList();
        var jobsByTask=new HashMap<String,Job>();
        var candidates=new ArrayList<Candidate>();
        for(var line:active.lines()) {
            var item=line.item();
            if(item.deleted() || !item.confirmed() || !Set.of("NO_REVIEW","INTERNAL_REPAIR","CLIENT_REPAIR").contains(line.delivery()))continue;
            var job=new Job(item.goalId(),item.clientAlias(),item.title(),item.version(),
                    line.deliveryDays()==null?null:item.deliveryDate(),item.zone());
            var execution=active.executions().get(item.goalId());
            String run=execution==null?null:execution.id();
            var current=tasks.getOrDefault(run,List.of());
            var task=current.size()==1?current.getFirst():null;
            if(task!=null)jobsByTask.put(task.id(),job);
            var pending=task==null?Set.<String>of():dependencies.getOrDefault(task.id(),Set.of());
            var matching=task==null?List.<Worker>of():workers.stream()
                    .filter(w->w.supports(task.required()) && FactoryTaskProfiles.matches(task.profile(),w)).toList();
            String hold=hold(line,execution,task,pending.size(),busy,matching,slots);
            if("NO_MATCH".equals(hold)){
                if(online.isEmpty())hold="OFFLINE";
                else if(online.stream().anyMatch(w->w.supports(task.required())))hold="PROFILE";
            }
            candidates.add(new Candidate(job,run,task,pending,matching,hold));
        }

        // The earliest confirmed deadline also applies to work it needs. Never move the actual agreement.
        var deadlines=deadlines(jobsByTask,dependencies);
        candidates.sort(Comparator.comparing((Candidate c)->c.task()==null?c.job().deadline():deadlines.get(c.task().id()).deadline())
                .thenComparingInt(c->c.matches().size()).thenComparing(c->c.job().goalId()));
        var baseline=allocate(candidates,slots);
        var target=baseline.get(first);
        boolean stale=!first.isEmpty() && (target==null || !target.reason().endsWith("_QUEUE"));
        boolean compare=!first.isEmpty() && !stale;
        if(compare)candidates.sort(Comparator.comparing(c->!c.job().goalId().equals(first)));
        var picks=compare?allocate(candidates,slots):baseline;
        int ready=0,queued=0,working=0;
        for(var pick:picks.values()) {
            if(pick.reason().equals("FIRST"))ready++;
            if(pick.reason().endsWith("_QUEUE"))queued++;
            if(pick.reason().equals("WORKING"))working++;
        }
        candidates.sort(Comparator.comparingInt(c->{
            String id=c.job().goalId();
            if(!baseline.get(id).reason().equals(picks.get(id).reason()))return 0;
            return picks.get(id).reason().equals("FIRST")?1:2;
        }));
        String owner=goals.jdbc().queryForList("SELECT id FROM authority_owner WHERE actor=?",String.class,active.actor())
                .stream().findFirst().orElse(null);
        var lines=new ArrayList<Line>();
        int start=page*PAGE_SIZE;
        for(int i=start;i<Math.min(candidates.size(),start+PAGE_SIZE);i++) {
            var c=candidates.get(i);
            var pick=picks.get(c.job().goalId());
            var before=baseline.get(c.job().goalId());
            var task=c.task();
            var prerequisite=c.pending().stream().map(jobsByTask::get).filter(Objects::nonNull)
                    .min(Comparator.comparing(Job::deadline).thenComparing(Job::goalId)).orElse(null);
            var urgentFor=task==null?null:deadlines.get(task.id());
            if(urgentFor!=null && !urgentFor.deadline().isBefore(c.job().deadline()))urgentFor=null;
            lines.add(new Line(c.job(),c.run(),task==null?null:task.member(),c.pending().size(),prerequisite,urgentFor,
                    task==null?null:c.matches().size(),
                    task==null?null:task.budget(),usage(usage,owner,c.run()),pick.reason(),pick.worker(),pick.behind(),
                    before.reason().equals(pick.reason())?null:before.reason(),blockage(pick.reason(),c,slots)));
        }
        return new BusinessAssignments(active.now().toEpochMilli(),candidates.size(),ready,queued,working,stale?"":first,
                stale,lines,start+PAGE_SIZE<candidates.size(),hiringGaps(candidates));
    }

    private static List<HiringGap> hiringGaps(List<Candidate> candidates) {
        var grouped=new LinkedHashMap<List<String>,List<GapSource>>();
        candidates.stream().filter(c->"NO_MATCH".equals(c.hold()) && !c.task().required().isEmpty())
                .sorted(Comparator.comparing(c->c.job().goalId())).forEach(c->{
                    var skills=c.task().required().stream().sorted().toList();
                    grouped.computeIfAbsent(skills,ignored->new ArrayList<>())
                            .add(new GapSource(c.job().goalId(),c.job().version(),c.run(),c.task().id()));
                });
        return grouped.entrySet().stream().filter(e->e.getValue().size()>=2)
                .map(e->new HiringGap(e.getKey(),e.getValue().size(),e.getValue().stream().limit(PAGE_SIZE).toList())).toList();
    }

    private static Blockage blockage(String reason,Candidate candidate,Integer slots) {
        var task=candidate.task();
        String id=task==null?null:task.id();
        return switch(reason) {
            case "FIRST","WORKING" -> null;
            case "NO_MATCH" -> new Blockage("CAPABILITY","MANAGER","TASK_CAPABILITIES",id,id,
                    task.required().stream().sorted().toList(),null);
            case "MEMBER_SKILLS" -> new Blockage("CAPABILITY","MANAGER","MEMBER_SELECTION",candidate.run(),null,List.of(),null);
            case "PROFILE","OFFLINE","CAPACITY","WORKER_QUEUE" ->
                    new Blockage("RESOURCE","MANAGER","FLEET",id,id,List.of(),null);
            case "MEMBER_STOPPED","MEMBER_BUSY","MEMBER_QUEUE" ->
                    new Blockage("RESOURCE","MANAGER","TEAM",task==null?null:task.memberId(),id,List.of(),null);
            case "FLEET_FULL","FLEET_QUEUE" ->
                    new Blockage("RESOURCE","MANAGER","FLEET_LIMIT",null,id,List.of(),slots);
            case "BUDGET","CHECK_COST" ->
                    new Blockage("RESOURCE","OWNER","COST_LEDGER",candidate.run(),id,List.of(),null);
            case "POLICY" ->
                    new Blockage("PERMISSION","OWNER",task.policyHold(),candidate.run(),id,List.of(),null);
            case "TOOL_APPROVAL" ->
                    new Blockage("PERMISSION","OWNER","TOOL_APPROVAL",task.approvalId(),id,List.of(),null);
            case "AUTHORIZATION_QUESTION" ->
                    new Blockage("PERMISSION","OWNER","FORMAL_QUESTION",task.questionId(),id,List.of(),null);
            case "WAITING_USER" ->
                    new Blockage("INPUT","OWNER",task!=null && task.questionId()!=null?"FORMAL_QUESTION":"WORKFLOW",
                            task!=null && task.questionId()!=null?task.questionId():candidate.run(),id,List.of(),null);
            case "DEPENDENCY" -> new Blockage("DEPENDENCY","MANAGER","PREREQUISITE",null,id,List.of(),null);
            case "INTERNAL_REPAIR","CLIENT_REPAIR","COMPLETED" ->
                    new Blockage("REVIEW","OWNER","DELIVERY",candidate.job().goalId(),id,List.of(),null);
            default -> new Blockage("CHECK","MANAGER","WORKFLOW",candidate.run(),id,List.of(),null);
        };
    }

    private static String hold(BusinessBriefing.Line line,WorkflowRuns.WishExecution execution,Task task,
                               int pending,Set<String> busy,List<Worker> matches,Integer slots) {
        if(line.delivery().endsWith("_REPAIR") && (line.execution()==null || "COMPLETED".equals(line.execution())))return line.delivery();
        if(line.execution()==null)return "NO_ASSIGNMENT";
        if(line.execution().equals("WAITING_MEMBER") && execution!=null && execution.memberWaitReason()!=null)
            return execution.memberWaitReason();
        if(line.execution().equals("WAITING_USER") && task!=null && task.state().equals("WAITING_INPUT")) {
            if(task.policyHold()!=null)return "POLICY";
            if(task.approvalId()!=null)return "TOOL_APPROVAL";
            if(task.authorizationQuestion())return "AUTHORIZATION_QUESTION";
            if(task.questionId()==null)return "WAITING_INPUT_RECORD";
        }
        if(!line.execution().equals("RUNNING"))return line.execution();
        if(task==null)return "CHECK_TASK";
        if(Set.of("CLAIMED","RUNNING","YIELDING").contains(task.state()))return "WORKING";
        if(pending>0)return "DEPENDENCY";
        if(!task.state().equals("READY"))return "CHECK_TASK";
        if(task.policyHold()!=null)return "POLICY";
        var budget=task.budget();
        if(budget!=null) {
            if(budget.uncertain())return "CHECK_COST";
            if(new BigDecimal(budget.attempt()).compareTo(new BigDecimal(budget.remaining()))>0)return "BUDGET";
        }
        if(!task.accepting())return "MEMBER_STOPPED";
        if(busy.contains(task.memberId()))return "MEMBER_BUSY";
        if(matches.isEmpty())return "NO_MATCH";
        if(matches.stream().noneMatch(w->w.activeLeases()<w.maxConcurrency()))return "CAPACITY";
        if(slots!=null && slots==0)return "FLEET_FULL";
        return null;
    }

    /** One next task per named employee in this trial. Actual work and reservations stay untouched. */
    private static Map<String,Pick> allocate(List<Candidate> candidates,Integer slots) {
        var people=new HashMap<String,String>();
        for(var c:candidates)if("WORKING".equals(c.hold()) && c.task().memberId()!=null)
            people.put(c.task().memberId(),c.job().clientAlias());
        var placed=new HashMap<Worker,List<Candidate>>();
        var picks=new HashMap<String,Pick>();
        int starts=0;
        for(var c:candidates) {
            String member=c.task()==null?null:c.task().memberId();
            String reason=c.hold();
            if(reason==null) {
                if(people.containsKey(member))reason="MEMBER_QUEUE";
                else if(slots!=null && starts>=slots)reason="FLEET_QUEUE";
                else if(!place(c,placed,new HashSet<>()))reason="WORKER_QUEUE";
                else {
                    starts++;
                    if(member!=null)people.put(member,c.job().clientAlias());
                    continue;
                }
            }
            String behind=reason.equals("MEMBER_QUEUE") || reason.equals("MEMBER_BUSY")?people.get(member):null;
            picks.put(c.job().goalId(),new Pick(reason,null,behind));
        }
        placed.forEach((worker,jobs)->jobs.forEach(c->
                picks.put(c.job().goalId(),new Pick("FIRST",worker.id().value(),null))));
        return picks;
    }

    // If a specialist is full, try another eligible slot for an earlier proposal without dropping that job.
    private static boolean place(Candidate job,Map<Worker,List<Candidate>> placed,Set<Worker> visited) {
        for(var worker:job.matches()) {
            var jobs=placed.computeIfAbsent(worker,w->new ArrayList<>());
            if(jobs.size()<worker.maxConcurrency()-worker.activeLeases()) {
                jobs.add(job);
                return true;
            }
        }
        for(var worker:job.matches()) {
            if(!visited.add(worker))continue;
            var jobs=placed.get(worker);
            for(int i=0;i<jobs.size();i++) {
                if(place(jobs.get(i),placed,visited)) {
                    jobs.set(i,job);
                    return true;
                }
            }
        }
        return false;
    }

    // Only unfinished task facts, never task instructions, reports or the contents of a member profile.
    private static void readTasks(GoalBusiness.Active active,GoalRepository goals,Map<String,List<Task>> tasks,Set<String> busy) {
        var runs=new HashSet<String>();
        for(var line:active.lines()) {
            var execution=active.executions().get(line.item().goalId());
            if(execution!=null)runs.add(execution.id());
        }
        goals.jdbc().query("""
                SELECT w.id,w.subject_id,w.state,w.required_capabilities,w.lease_token IS NOT NULL AS leased,
                       a.member_id,m.name,m.state AS member_state,r.profile_json,
                       p.policy_json,p.revoked,p.paused,p.expires_ms,b.limit_value,b.used_value,b.reserved_value,b.unknown_count,
                       q.id AS question_id,q.payload_json,
                       (SELECT ap.id FROM execution_tool_approval ap
                        JOIN execution_yield y ON y.task_id=w.id AND y.attempt_id=ap.attempt_id
                           AND y.operation_id=ap.id AND y.state='ACKNOWLEDGED'
                        WHERE w.state='WAITING_INPUT' AND ap.task_id=w.id AND ap.plan_id=e.id AND ap.owner_id=o.id
                          AND ap.state='PENDING' AND ap.expires_ms>? AND ap.policy_digest=p.digest
                          AND ap.generation=p.generation ORDER BY ap.created_ms,ap.id LIMIT 1) AS approval_id
                FROM work_task w JOIN workflow_execution e ON e.id=w.subject_id AND w.subject_type='flexible-plan'
                LEFT JOIN authority_owner o ON o.actor=e.actor
                LEFT JOIN worker_team_task t ON t.task_id=w.id AND t.run_id=e.id
                LEFT JOIN worker_team_assignment a ON a.run_id=t.run_id AND a.node_key=t.node_key
                LEFT JOIN worker_team_member m ON m.id=a.member_id AND m.actor=e.actor
                LEFT JOIN workflow_task_runtime r ON r.task_id=w.id
                LEFT JOIN execution_policy p ON p.plan_id=e.id AND p.owner_id=o.id
                LEFT JOIN execution_budget b ON b.plan_id=p.plan_id AND b.dimension='COST_MICROS' AND b.loop_id=''
                LEFT JOIN formal_question_slot qs ON qs.source_task_id=w.id AND qs.successor_task_id IS NULL AND w.state='WAITING_INPUT'
                LEFT JOIN formal_question q ON q.id=qs.question_id AND q.plan_id=e.id AND q.owner_id=o.id AND q.state='OPEN'
                WHERE e.actor=? AND (w.lease_token IS NOT NULL OR w.state IN ('READY','BLOCKED','CLAIMED','RUNNING','YIELDING','WAITING_INPUT'))
                """,rs->{
            String run=rs.getString("subject_id"),member=rs.getString("member_id"),state=rs.getString("state");
            if(member!=null && (rs.getBoolean("leased") || Set.of("CLAIMED","RUNNING","YIELDING").contains(state)))busy.add(member);
            if(!runs.contains(run))return;
            String runtime=rs.getString("profile_json");
            String hold=null;
            if(rs.getString("policy_json")!=null) {
                if(rs.getBoolean("revoked"))hold="POLICY_REVOKED";
                else if(rs.getLong("expires_ms")<=active.now().toEpochMilli())hold="POLICY_EXPIRED";
                else if(rs.getBoolean("paused"))hold="POLICY_PAUSED";
            }
            String question=rs.getString("question_id");
            boolean authorization=question!=null
                    && goals.decode(rs.getString("payload_json"),QuestionContract.Question.class).kind()==QuestionContract.Kind.AUTHORIZATION;
            var task=new Task(rs.getString("id"),state,member,rs.getString("name"),
                    member==null || "ACTIVE".equals(rs.getString("member_state")),
                    CapabilitySetCodec.decode(rs.getString("required_capabilities")),
                    runtime==null?null:goals.decode(runtime,RuntimeProfile.class),hold,budget(goals,rs),
                    rs.getString("approval_id"),question,authorization);
            tasks.computeIfAbsent(run,id->new ArrayList<>()).add(task);
        },active.now().toEpochMilli(),active.actor());
    }

    private static Map<String,Set<String>> dependencies(GoalRepository goals,String actor) {
        var jdbc=goals.jdbc();
        var rows=jdbc.queryForList("""
                SELECT w.id AS task,p.id AS predecessor,x.successor_task_id,source.id AS source_run
                FROM work_task w JOIN workflow_execution e ON w.subject_type='flexible-plan' AND e.id=w.subject_id
                JOIN work_task_dependency d ON d.task_id=w.id JOIN work_task p ON p.id=d.depends_on_task_id
                LEFT JOIN execution_context x ON x.task_id=p.id
                LEFT JOIN workflow_execution source ON p.subject_type='flexible-plan' AND source.id=p.subject_id AND source.actor=e.actor
                WHERE e.actor=? AND w.state IN ('READY','BLOCKED')
                  AND (source.id IS NULL OR p.state<>'COMPLETED' OR x.successor_task_id IS NOT NULL)
                """,actor);
        var pending=new HashMap<String,Set<String>>();
        for(var row:rows) {
            String id=(String)row.get("predecessor");
            if(row.get("source_run")!=null && row.get("successor_task_id")!=null) {
                id=TaskLineage.current(jdbc,new TaskId(id)).value();
                if(!jdbc.queryForList("""
                        SELECT id FROM work_task WHERE id=? AND subject_id=? AND subject_type='flexible-plan' AND state='COMPLETED'
                        """,String.class,id,row.get("source_run")).isEmpty())continue;
            }
            pending.computeIfAbsent((String)row.get("task"),key->new HashSet<>()).add(id);
        }
        return pending;
    }

    // Visit the most urgent order first. The first visit fixes a task's priority even for shared or cyclic dependencies.
    private static Map<String,Job> deadlines(Map<String,Job> jobs,Map<String,Set<String>> dependencies) {
        var result=new HashMap<String,Job>();
        var ids=new ArrayList<>(jobs.keySet());
        ids.sort(Comparator.comparing((String id)->jobs.get(id).deadline()).thenComparing(id->id));
        var todo=new ArrayDeque<String>();
        for(String id:ids) {
            todo.add(id);
            while(!todo.isEmpty()){
                String task=todo.remove();
                if(jobs.containsKey(task) && result.putIfAbsent(task,jobs.get(id))==null)
                    todo.addAll(dependencies.getOrDefault(task,Set.of()));
            }
        }
        return result;
    }

    private static Budget budget(GoalRepository goals,ResultSet rs) throws SQLException {
        String json=rs.getString("policy_json");
        if(json==null)return null;
        var rule=goals.decode(json,GuardContract.Policy.class).budget();
        if(rs.getLong("unknown_count")>0)return new Budget(null,null,null,true);
        if(rs.getObject("limit_value")==null || rule.attemptCostMicros()==0 || rule.price()==null)return null;
        var available=rs.getBigDecimal("limit_value").subtract(rs.getBigDecimal("used_value")).subtract(rs.getBigDecimal("reserved_value"));
        return new Budget(rule.price().unit(),amount(BigDecimal.valueOf(rule.attemptCostMicros())),amount(available),false);
    }

    private static String amount(BigDecimal micros) {
        return micros.movePointLeft(6).stripTrailingZeros().toPlainString();
    }

    private static Usage usage(ModelUsageView usage,String owner,String run) {
        if(owner==null || run==null)return null;
        var data=usage.summary(owner,new ModelUsageView.Query(run,null));
        if(((Number)data.totals().get("calls")).intValue()==0)return null;
        var costs=new TreeMap<String,String>();
        for(var row:data.currencies())costs.put((String)row.get("currency"),amount(new BigDecimal(row.get("known_cost_micros").toString())));
        return new Usage(costs,((Number)data.totals().get("without_estimate")).intValue());
    }
}
