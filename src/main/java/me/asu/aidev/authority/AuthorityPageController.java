package me.asu.aidev.authority;

import java.util.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
public class AuthorityPageController {
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.execution.guard.ToolApprovals toolApprovals;
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.execution.config.FactoryWorkerRegistry factoryWorkers;
    public record PendingItem(String id,String kind,String state,String summary,String href,long recordedAt,boolean needsHuman,boolean canAct) {}
    private static String url(String value){return java.net.URLEncoder.encode(value,java.nio.charset.StandardCharsets.UTF_8);}
    private static String preview(String value){return value.substring(0,Math.min(240,value.length()));}
    @PostMapping("/api/r1/authority/questions/inbox") @ResponseBody public Object inbox() {
        String actor=boundary.human();
        if(actor==null||boundary.delegated())return org.springframework.http.ResponseEntity.status(403).body(Map.of("error","Current human required"));
        boolean operate=!consoleSecurity.currentDelegationAuthority(actor,"A19_ANSWER").isEmpty(),approve=!consoleSecurity.currentDelegationAuthority(actor,"A18_BUDGET").isEmpty();
        if(!operate&&!approve)return org.springframework.http.ResponseEntity.status(403).body(Map.of("error","Operation or approval role required"));
        var items=new ArrayList<PendingItem>();
        items.addAll(repo.jdbc().query("""
            SELECT q.id,q.state,q.payload_json,q.updated_ms FROM formal_question q
              JOIN authority_owner o ON o.id=q.owner_id WHERE o.actor=?
             ORDER BY CASE q.state WHEN 'OPEN' THEN 0 WHEN 'ANSWERED' THEN 1 ELSE 2 END,q.updated_ms DESC,q.id LIMIT 100
            """,(rs,i)->{
                var q=repo.decode(rs.getString("payload_json"),me.asu.aidev.questions.QuestionContract.Question.class);
                return new PendingItem(rs.getString("id"),"QUESTION",rs.getString("state"),preview(q.question()),
                        "/ui/questions?questionId="+url(rs.getString("id")),rs.getLong("updated_ms"),rs.getString("state").equals("OPEN"),operate);
            },actor));
        for(var item:toolApprovals.inbox()) {
            var a=item.approval();
            items.add(new PendingItem(a.id(),"TOOL_APPROVAL",a.state(),a.binding().action().name(),
                    "/ui/configurations?view=command-approval&planId="+url(item.planId())+"&approvalId="+url(a.id()),item.createdAt(),a.state().equals("PENDING")&&a.quiescent(),approve));
        }
        items.sort(Comparator.comparing(PendingItem::needsHuman).reversed().thenComparing(Comparator.comparingLong(PendingItem::recordedAt).reversed()).thenComparing(PendingItem::id));
        return Map.of("items",items,"perSourceLimit",100,"observedAt",System.currentTimeMillis());
    }
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.webconsole.security.WebConsoleSecurityService consoleSecurity;
    @GetMapping("/ui/questions") public String questions(Model model) {
        String actor=Objects.requireNonNull(boundary.human(),"Authenticated human required");
        boolean operate=!consoleSecurity.currentDelegationAuthority(actor,"A19_ANSWER").isEmpty(),approve=!consoleSecurity.currentDelegationAuthority(actor,"A18_BUDGET").isEmpty();
        if(!operate&&!approve) throw new SecurityException("Current operation or approval role required");
        model.addAttribute("questionCanOperate",operate);
        return "ui/questions";
    }
    @org.springframework.beans.factory.annotation.Autowired private me.asu.aidev.execution.config.ExecutionConfigurations configurations;
    @GetMapping("/ui/configurations") public String configurations(Model model,@RequestParam(defaultValue="") String view,
            @RequestParam(defaultValue="") String planId) {
        String template=switch(view) {
            case "workbench" -> "ui/worker-workbench";
            case "command-approval" -> "ui/command-approval";
            case "observations" -> "ui/execution-observations";
            case "roles" -> "ui/roles";
            default -> null;
        };
        if(template==null)return "redirect:/ui/tasks";
        String actor=Objects.requireNonNull(boundary.human(),"Authenticated human required");
        if(view.equals("command-approval")) {
            model.addAttribute("toolApprovalPlans",repo.jdbc().queryForList("""
                SELECT p.plan_id FROM execution_policy p JOIN authority_owner o ON o.id=p.owner_id
                 WHERE o.actor=? AND p.plan_id=?
                """,String.class,actor,planId));
            return template;
        }
        var owners=repo.jdbc().queryForList("SELECT id FROM authority_owner WHERE actor=?",String.class,actor);
        model.addAttribute("ownerId",owners.size()==1?owners.getFirst():"");
        if(view.equals("workbench"))model.addAttribute("toolApprovalPlans",repo.jdbc().queryForList(
                "SELECT p.plan_id FROM execution_policy p JOIN authority_owner o ON o.id=p.owner_id WHERE o.actor=? ORDER BY p.plan_id",String.class,actor));
        model.addAttribute("categories",configurations.categories());
        model.addAttribute("methods",configurations.catalogue().methods());
        return template;
    }
    private final AuthorityRepository repo;private final AuthorityBoundary boundary;
    public AuthorityPageController(AuthorityRepository repo,AuthorityBoundary boundary) { this.repo=repo;this.boundary=boundary; }
    @GetMapping("/ui/agent-factory")
    public String agentFactory(@RequestParam Map<String,String> query,
                               org.springframework.web.servlet.mvc.support.RedirectAttributes redirect) {
        Objects.requireNonNull(boundary.human(),"Authenticated human required");
        if(!"models".equals(query.get("view"))) return "redirect:/ui/workers#team-members-title";
        for(String key : List.of("runtime","model","effort"))
            if(query.containsKey(key)) redirect.addAttribute(key,query.get(key));
        return "redirect:/ui/workers#factory-runtime";
    }
    @GetMapping("/ui/authority") public String authorityPage(Model model) {
        return page(model);
    }
    /** Keep the existing plan-management bookmark. */
    @GetMapping("/ui/delegation") public String delegation() {
        Objects.requireNonNull(boundary.human(),"Authenticated human required");
        return "redirect:/ui/agents";
    }
    public String page(Model model) {
        String actor=Objects.requireNonNull(boundary.human(),"Authenticated human required");
        model.addAttribute("audit",repo.encode(repo.recentAudit(actor)));
        // SQLite returns numeric flags in raw row maps. Thymeleaf conditions need booleans.
        model.addAttribute("executionPolicies",repo.jdbc().query("""
                SELECT p.plan_id,p.revision,p.paused,p.revoked,COALESCE(NULLIF(t.instruction,''),p.plan_id) AS title
                  FROM execution_policy p JOIN authority_owner o ON o.id=p.owner_id
                  LEFT JOIN work_task t ON t.id=p.plan_id
                 WHERE o.actor=? ORDER BY p.confirmed_ms DESC LIMIT 100
                """,(rs,i)->Map.of("plan_id",rs.getString("plan_id"),"revision",rs.getLong("revision"),
                        "paused",rs.getBoolean("paused"),"revoked",rs.getBoolean("revoked"),
                        "title",rs.getString("title")),actor));
        var effects=repo.jdbc().queryForList("""
                SELECT e.operation_id,e.task_id,e.attempt_id,e.tool_id,e.state,
                       COALESCE(NULLIF(t.instruction,''),e.task_id) AS title
                  FROM execution_operation e JOIN execution_policy p ON p.plan_id=e.plan_id
                  JOIN work_task t ON t.id=e.task_id JOIN authority_owner o ON o.id=p.owner_id
                 WHERE o.actor=? AND e.state IN ('STARTED','UNKNOWN') ORDER BY e.started_ms DESC LIMIT 100
                """,actor);
        model.addAttribute("executionEffects",repo.encode(effects));
        var candidates=stopCandidates(actor,null);
        model.addAttribute("stopCandidates",candidates);
        // Guard blocks confirmation on both states, even before lease recovery marks a lost operation UNKNOWN.
        var stoppingTasks=new HashSet<>();
        for(var candidate:candidates) stoppingTasks.add(candidate.get("taskId"));
        model.addAttribute("unknownOperations",effects.stream().filter(e->"UNKNOWN".equals(e.get("state"))
                || stoppingTasks.contains(e.get("task_id"))).toList());
        model.addAttribute("executionMeters",repo.encode(repo.jdbc().queryForList("""
                SELECT m.attempt_id,m.task_id,m.usage_unknown,m.time_unknown,
                       m.settled AND p.price_unit IS NOT NULL AND m.cost_micros IS NULL AS cost_unknown
                  FROM execution_meter m JOIN execution_policy p ON p.plan_id=m.plan_id JOIN authority_owner o ON o.id=p.owner_id
                 WHERE o.actor=? AND (m.usage_unknown OR m.time_unknown
                        OR (m.settled AND p.price_unit IS NOT NULL AND m.cost_micros IS NULL))
                 ORDER BY m.started_ms DESC LIMIT 100
                """,actor)));
        return "ui/authority";
    }

    @GetMapping("/api/r1/authority/execution-tasks/{task}/recovery") @ResponseBody
    public Object recovery(@PathVariable String task,jakarta.servlet.http.HttpSession session) {
        String actor=boundary.human();
        if(actor==null||boundary.delegated()||!consoleSecurity.role(session).canApprove())
            return org.springframework.http.ResponseEntity.status(403).body(Map.of("error","Approval permission is required to confirm a stop."));
        var candidates=stopCandidates(actor,task);
        if(candidates.isEmpty())return org.springframework.http.ResponseEntity.status(404).body(Map.of("error","No current execution is awaiting stop confirmation."));
        var candidate=candidates.getFirst();
        var digests=new HashMap<List<String>,String>();
        var effects=repo.jdbc().query("""
                SELECT e.operation_id,e.tool_id,e.resource,e.evidence_ref,e.attempt_id,
                       f.worker_id IS NOT NULL AND w.status='OFFLINE'
                           AND w.registered_at_epoch_ms<=a.created_at_epoch_ms AS local_worker
                  FROM execution_operation e
                  JOIN execution_attempt a ON a.id=e.attempt_id AND a.task_id=e.task_id
                  LEFT JOIN worker w ON w.id=a.worker_id AND w.id=e.worker_id
                  LEFT JOIN factory_worker_registration f ON f.worker_id=w.id
                 WHERE e.task_id=? AND e.state IN ('STARTED','UNKNOWN')
                 ORDER BY e.started_ms,e.operation_id LIMIT 100
                """,(rs,i)->{
                    String reference=rs.getString("evidence_ref"),attempt=rs.getString("attempt_id");
                    var effect=new LinkedHashMap<String,Object>();
                    effect.put("id",rs.getString("operation_id"));
                    effect.put("tool",rs.getString("tool_id"));
                    effect.put("resource",rs.getString("resource"));
                    effect.put("evidenceRef",reference);
                    String digest=reference!=null&&rs.getBoolean("local_worker")
                            ?digests.computeIfAbsent(List.of(attempt,reference),key->factoryWorkers.attemptEvidenceDigest(reference,task,attempt)):"";
                    effect.put("evidenceDigest",digest);
                    return effect;
                },task);
        return Map.of("candidate",candidate,"effects",effects);
    }

    private List<Map<String,Object>> stopCandidates(String actor,String task) {
        return repo.jdbc().query("""
                SELECT t.id AS task_id,a.id AS attempt_id,ep.plan_id AS plan_id,a.attempt_no,a.worker_id,
                       COALESCE(t.instruction,t.id) AS plan_title,
                       t.subject_type = 'user-task' AS direct_task,
                       t.lease_acquired_at_epoch_ms AS claimed_at,FALSE AS workflow,
                       CASE WHEN f.worker_id IS NOT NULL AND w.status='OFFLINE'
                                 AND w.registered_at_epoch_ms<=t.lease_acquired_at_epoch_ms THEN 1 ELSE 0 END AS local_exit
                  FROM work_task t JOIN execution_attempt a ON a.task_id=t.id AND a.lease_token=t.lease_token
                  LEFT JOIN execution_context x ON x.task_id=t.id
                  LEFT JOIN execution_policy ep ON ep.plan_id=x.plan_id
                  LEFT JOIN authority_owner o ON o.id=ep.owner_id
                  LEFT JOIN worker w ON w.id=a.worker_id
                  LEFT JOIN factory_worker_registration f ON f.worker_id=w.id
                 WHERE (o.actor=? OR (x.task_id IS NULL AND t.subject_id=? AND EXISTS (
                     SELECT 1 FROM work_task_control_event c WHERE c.task_id=t.id AND c.attempt_id=a.id
                       AND c.action='TASK_RESUME_ENABLED')))
                   AND (a.state='RUNNING' OR (a.state='CLAIMED' AND x.task_id IS NOT NULL))
                   AND t.subject_type = 'user-task'
                   AND t.state IN ('CLAIMED','RUNNING','YIELDING') AND (t.lease_expires_at_epoch_ms<=? OR a.stop_requested_at_epoch_ms IS NOT NULL)
                   AND (? IS NULL OR t.id=?)
                 ORDER BY t.lease_expires_at_epoch_ms DESC,t.id LIMIT 100
                """,(rs,i)->{
                    var item=new LinkedHashMap<String,Object>();
                    String worker=rs.getString("worker_id");
                    item.put("taskId",rs.getString("task_id"));
                    item.put("attemptId",rs.getString("attempt_id"));
                    item.put("planId",rs.getString("plan_id"));
                    item.put("workflow",rs.getBoolean("workflow"));
                    item.put("directTask",rs.getBoolean("direct_task"));
                    item.put("label",preview(rs.getString("plan_title"))+" · #"+rs.getInt("attempt_no")+" · "+worker);
                    var evidence=task!=null&&rs.getBoolean("local_exit")?factoryWorkers.exitEvidence(worker,rs.getLong("claimed_at")):null;
                    item.put("evidenceRef",evidence==null?"":evidence.reference());
                    item.put("evidenceDigest",evidence==null?"":evidence.digest());
                    return item;
                },actor,actor,System.currentTimeMillis(),task,task);
    }
}
