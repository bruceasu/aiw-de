package me.asu.aidev.workflow.protocol.http;

import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.*;
import me.asu.aidev.goal.application.GoalImages.Image;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.workflow.application.WorkflowKnowledge;
import me.asu.aidev.workflow.application.WorkflowRuns;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

@Controller
public class WorkflowConsole {
    private final WorkflowRuns workflows;
    private final WebConsoleSecurityService security;
    @org.springframework.beans.factory.annotation.Autowired
    private WorkflowKnowledge knowledge;
    public WorkflowConsole(WorkflowRuns workflows,WebConsoleSecurityService security) {this.workflows=workflows;this.security=security;}
    public record Search(String query) {}
    public record BriefTrial(String input,String report) {}
    public record Control(long version,String action,String answer,List<Image> images) {}
    public record Supplement(String requestId,String text,String mode,List<Image> images) {}
    public record Amendment(long version,String requestId,String node,List<String> nodes,String change,String mode,List<Image> images) {
        public Amendment(long version,String requestId,String node,List<String> nodes,String change,String mode) { this(version,requestId,node,nodes,change,mode,List.of()); }
        public Amendment(long version,String requestId,String node,List<String> nodes,String change) { this(version,requestId,node,nodes,change,null); }
        public Amendment(long version,String requestId,String node,String change) { this(version,requestId,node,null,change,null); }
    }
    public record AmendmentDecision(long version,String proposalId,boolean apply) {}
    @PostMapping("/api/r1/workflows/executions/{id}/amendments") @ResponseBody public Object propose(@PathVariable String id,@RequestBody Amendment input,HttpSession session) {
        security.requireOperator(session);
        requireSharedToolAdmin(id,session);
        if("STRUCTURE".equals(input.mode()))return workflows.proposeStructure(id,input.version(),input.requestId(),input.change(),input.images());
        if(input.mode()!=null&&!input.mode().isBlank()&&!"CONTENT".equals(input.mode()))throw new IllegalArgumentException("Unknown amendment mode");
        var nodes=input.nodes();
        if(nodes==null||nodes.isEmpty())nodes=input.node()==null?List.of():List.of(input.node());
        return workflows.propose(id,input.version(),input.requestId(),nodes,input.change(),input.images());
    }
    @PostMapping("/api/r1/workflows/executions/{id}/amendments/decision") @ResponseBody public Object decide(@PathVariable String id,@RequestBody AmendmentDecision input,HttpSession session) {
        requireSharedToolAdmin(id,session);
        security.requireOperator(session);return workflows.decideProposal(id,input.version(),input.proposalId(),input.apply());
    }
    @GetMapping("/api/r1/workflows/caretaker-alerts") @ResponseBody public Object caretakerAlerts(HttpSession session) {
        security.requireOperator(session);return workflows.caretakerAlerts();
    }
    @PostMapping("/api/r1/workflows/brief/check") @ResponseBody
    public ResponseEntity<?> checkBrief(@RequestBody BriefTrial trial,HttpSession session) {
        security.requireOperator(session);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(workflows.checkBrief(trial.input(),trial.report()));
    }
    private boolean canReadKnowledge(HttpSession session) {
        return knowledge.enabled() && security.role(session).canAdmin()
                && security.configuredAdministratorActor().equals(security.actor(session));
    }
    @PostMapping("/api/r1/workflows/knowledge/search") @ResponseBody
    public ResponseEntity<?> search(@RequestBody Search input,HttpSession session) throws IOException {
        if(!canReadKnowledge(session))throw new SecurityException();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(knowledge.search(input.query()));
    }
    @PostMapping("/api/r1/workflows/knowledge/preview") @ResponseBody
    public ResponseEntity<?> preview(@RequestBody WorkflowKnowledge.Ref input,HttpSession session) throws IOException {
        if(!canReadKnowledge(session))throw new SecurityException();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(knowledge.read(input));
    }
    @GetMapping("/api/r1/workflows/executions/{id}/progress") @ResponseBody
    public WorkflowRuns.Progress progress(@PathVariable String id,HttpSession session) {
        security.requireOperator(session);return workflows.progress(id);
    }
    @GetMapping("/api/r1/workflows/executions/{id}") @ResponseBody public Object view(@PathVariable String id,HttpSession session) {
        security.requireOperator(session);return workflows.view(id);
    }
    @PostMapping("/api/r1/workflows/executions/{id}/control") @ResponseBody public Object control(@PathVariable String id,@RequestBody Control input,HttpSession session) {
        if("retry".equals(input.action()))requireSharedToolAdmin(id,session);
        security.requireOperator(session);return workflows.control(id,input.version(),input.action(),input.answer(),input.images());
    }
    private void requireSharedToolAdmin(String id,HttpSession session) {
        if(!security.role(session).canAdmin()&&workflows.hasSharedTools(id,security.actor(session)))security.requireAdmin(session);
    }
    @PostMapping("/api/r1/workflows/executions/{id}/inputs") @ResponseBody public Object supplement(@PathVariable String id,@RequestBody Supplement input,HttpSession session) {
        security.requireOperator(session);return workflows.supplement(id,input.requestId(),input.text(),input.mode(),input.images());
    }
    @ExceptionHandler(IOException.class) @ResponseBody public ResponseEntity<?> unavailable() {
        return ResponseEntity.status(503).body(Map.of("error","Knowledge is unavailable or returned an invalid response. Check the connection and retry."));
    }
    @ExceptionHandler(SecurityException.class) @ResponseBody public ResponseEntity<?> denied() {
        return ResponseEntity.status(403).body(Map.of("error","This workflow belongs to another user or needs a current login."));
    }
    @ExceptionHandler(NoSuchElementException.class) @ResponseBody public ResponseEntity<?> missing() {
        return ResponseEntity.status(404).body(Map.of("error","Workflow or execution not found."));
    }
    @ExceptionHandler(IllegalArgumentException.class) @ResponseBody public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.unprocessableContent().body(Map.of("error",Objects.toString(error.getMessage(),"Invalid workflow input")));
    }
    @ExceptionHandler(IllegalStateException.class) @ResponseBody public ResponseEntity<?> changed(IllegalStateException error) {
        return ResponseEntity.status(409).body(Map.of("error",Objects.toString(error.getMessage(),"Workflow state changed")));
    }
}
