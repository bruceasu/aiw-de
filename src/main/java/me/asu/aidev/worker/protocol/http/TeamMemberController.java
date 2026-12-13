package me.asu.aidev.worker.protocol.http;

import jakarta.servlet.http.HttpSession;
import java.util.Map;
import java.util.NoSuchElementException;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.worker.application.ManagerPatrol;
import me.asu.aidev.worker.application.MemberImprovements;
import me.asu.aidev.worker.application.MemberReviews;
import me.asu.aidev.worker.application.TeamMembers;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/r1/team-members")
public class TeamMemberController {
    private final TeamMembers members;private final WebConsoleSecurityService security;private final AuthorityRepository db;
    private final MemberReviews reviews;
    private final ManagerPatrol patrol;
    private final MemberImprovements improvements;
    public TeamMemberController(TeamMembers members,WebConsoleSecurityService security,AuthorityRepository db,
                                MemberReviews reviews,ManagerPatrol patrol,MemberImprovements improvements){
        this.members=members;this.security=security;this.db=db;this.reviews=reviews;
        this.patrol=patrol;this.improvements=improvements;
    }
    private String actor(HttpSession session){security.requireOperator(session);return security.actor(session);}
    public record State(long revision,String action) {}
    @GetMapping public Object list(HttpSession session,@RequestParam(defaultValue="false") boolean archived){return members.list(actor(session),archived);}
    @PostMapping public Object save(HttpSession session,@RequestBody String raw){String actor=actor(session);if(raw.length()>2097152)throw new IllegalArgumentException("Member profile is too large");return members.save(actor,db.decode(raw,TeamMembers.Save.class));}
    @GetMapping("/{id}") public Object read(HttpSession session,@PathVariable String id){return members.get(actor(session),id);}
    @GetMapping("/{id}/history") public Object history(HttpSession session,@PathVariable String id){return members.history(actor(session),id);}
    @GetMapping("/{id}/reviews")
    public MemberReviews.Page reviews(HttpSession session, @PathVariable String id,
                                      @RequestParam(defaultValue="ALL") String view, @RequestParam(defaultValue="0") int page) {
        return reviews.page(actor(session), id, view, page);
    }
    @GetMapping("/{id}/reviews/history")
    public Object reviewHistory(HttpSession session, @PathVariable String id, @RequestParam String attemptId) {
        return reviews.history(actor(session), id, attemptId);
    }
    @GetMapping("/{id}/reviews/trial")
    public MemberReviews.Trial trial(HttpSession session, @PathVariable String id, @RequestParam String commandId) {
        return reviews.trial(actor(session), id, commandId);
    }
    @PostMapping("/{id}/reviews")
    public MemberReviews.Review decide(HttpSession session, @PathVariable String id, @RequestBody String raw) {
        String actor = actor(session);
        if (raw.length() > 24_000) throw new IllegalArgumentException("Review is too large");
        return reviews.decide(actor, id, db.decodeComplete(raw, MemberReviews.Decision.class));
    }
    @GetMapping("/improvements")
    public MemberImprovements.Page improvements(HttpSession session,@RequestParam(defaultValue="0") int page) {
        return improvements.page(actor(session),page);
    }
    @PostMapping("/improvements/scan")
    public Object scan(HttpSession session) {
        return Map.of("created",patrol.scan(actor(session)));
    }
    @GetMapping("/improvements/{id:[a-f0-9]+}")
    public MemberImprovements.Detail improvement(HttpSession session,@PathVariable String id,
                                                  @RequestParam(required=false) String ref) {
        return improvements.detail(actor(session),id,ref);
    }
    @PostMapping("/improvements/{id}/draft")
    public MemberImprovements.Detail saveDraft(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>100_000)throw new IllegalArgumentException("Skill draft is too large.");
        return improvements.save(actor,id,db.decodeComplete(raw,MemberImprovements.Save.class));
    }
    @PostMapping("/improvements/{id}/evaluate")
    public MemberImprovements.Detail evaluate(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>1024)throw new IllegalArgumentException("Comparison request is too large.");
        return improvements.evaluate(actor,id,db.decodeComplete(raw,MemberImprovements.Evaluate.class));
    }
    @PostMapping("/improvements/{id}/decision")
    public MemberImprovements.Detail decideImprovement(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        security.requireApprover(session);
        if(raw.length()>8000)throw new IllegalArgumentException("Decision is too large.");
        return improvements.decide(actor,id,db.decodeComplete(raw,MemberImprovements.Decide.class));
    }
    @GetMapping("/{id}/skills/{ref}/versions") public TeamMembers.SkillHistory skillHistory(HttpSession session,@PathVariable String id,@PathVariable String ref){return members.skillHistory(actor(session),id,ref);}
    @GetMapping("/{id}/skills/{ref}/versions/{version}") public TeamMembers.SkillContent skillVersion(HttpSession session,@PathVariable String id,@PathVariable String ref,@PathVariable int version){return members.skillVersion(actor(session),id,ref,version);}
    @PostMapping("/{id}/skills/{ref}/restore") public TeamMembers.SkillHistory restoreSkill(HttpSession session,@PathVariable String id,@PathVariable String ref,@RequestBody RestoreSkillRequest request){if(request==null)throw new IllegalArgumentException("Skill restore request required");return members.restoreSkill(actor(session),id,ref,request.expectedVersion(),request.targetVersion());}
    @GetMapping("/{id}/experience-source") public Object experienceSource(HttpSession session,@PathVariable String id,@RequestParam String runId){return members.evidence(actor(session),id,runId);}
    @GetMapping("/{id}/export") public Object export(HttpSession session,@PathVariable String id){return Map.of("protocol","aiw.team-member.v1","member",members.get(actor(session),id),"scope","Member settings, explicitly attached reference text and human-confirmed experience only; external knowledge services and model credentials are not included.");}
    @PostMapping("/{id}/state") public Object state(HttpSession session,@PathVariable String id,@RequestBody State input){return members.state(actor(session),id,input.revision(),input.action());}
    public record RestoreSkillRequest(int expectedVersion,int targetVersion) {}
    @ExceptionHandler(SecurityException.class) public ResponseEntity<?> denied(){return ResponseEntity.status(403).body(Map.of("error","Operator login required"));}
    @ExceptionHandler(NoSuchElementException.class) public ResponseEntity<?> missing(){return ResponseEntity.status(404).body(Map.of("error","Member not found"));}
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(IllegalArgumentException error){return ResponseEntity.unprocessableContent().body(Map.of("error",error.getMessage()));}
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<?> changed(IllegalStateException error){return ResponseEntity.status(409).body(Map.of("error",error.getMessage()));}
}
