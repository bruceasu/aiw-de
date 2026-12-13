package me.asu.aidev.goal.protocol.http;

import jakarta.servlet.http.HttpSession;
import java.util.Map;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.goal.application.GoalBusiness;
import me.asu.aidev.goal.application.GoalDelivery;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Human console only. No business fields on the goal, employee or secretary protocols. */
@RestController
@RequestMapping("/api/r1/goals")
public class GoalBusinessController {
    private final GoalBusiness business;
    private final WebConsoleSecurityService security;
    private final AuthorityRepository db;

    public GoalBusinessController(GoalBusiness business,WebConsoleSecurityService security,AuthorityRepository db) {
        this.business=business;this.security=security;this.db=db;
    }

    private String actor(HttpSession session) {
        security.requireOperator(session);
        return security.actor(session);
    }

    private <T> ResponseEntity<T> response(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    @GetMapping("/business/items")
    public ResponseEntity<?> items(HttpSession session,@RequestParam(defaultValue="false") boolean paused,
                                   @RequestParam(defaultValue="0") int page) {
        return response(business.list(actor(session),paused,page));
    }

    @GetMapping("/business/briefing")
    public ResponseEntity<?> briefing(HttpSession session,@RequestParam(defaultValue="all") String view,
                                     @RequestParam(defaultValue="0") int page) {
        return response(business.briefing(actor(session),view,page,java.time.Instant.now()));
    }

    @GetMapping("/business/assignments")
    public ResponseEntity<?> assignments(HttpSession session,@RequestParam(defaultValue="") String first,
                                        @RequestParam(defaultValue="0") int page) {
        return response(business.assignments(actor(session),first,page,java.time.Instant.now()));
    }

    @GetMapping("/{id}/business")
    public ResponseEntity<?> detail(HttpSession session,@PathVariable String id) {
        return response(business.read(actor(session),id));
    }

    @GetMapping("/{id}/business/history")
    public ResponseEntity<?> history(HttpSession session,@PathVariable String id,@RequestParam(defaultValue="0") int page) {
        return response(business.history(actor(session),id,page));
    }

    @GetMapping("/{id}/business/delivery")
    public ResponseEntity<?> delivery(HttpSession session,@PathVariable String id) {
        return response(business.delivery(actor(session),id));
    }

    @GetMapping("/{id}/business/methods/{entry}")
    public ResponseEntity<?> method(HttpSession session,@PathVariable String id,@PathVariable int entry) {
        return response(business.method(actor(session),id,entry));
    }

    @GetMapping("/{id}/business/trials/{entry}/role")
    public ResponseEntity<?> trialRole(HttpSession session,@PathVariable String id,@PathVariable int entry) {
        return response(Map.of("role",business.trialRole(actor(session),id,entry)));
    }

    @GetMapping("/{id}/business/economics")
    public ResponseEntity<?> economics(HttpSession session,@PathVariable String id) {
        return response(business.economics(actor(session),id));
    }

    @PostMapping("/{id}/business/delivery")
    public ResponseEntity<?> recordDelivery(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>12_000)throw new IllegalArgumentException("The delivery record is too long.");
        return response(business.recordDelivery(actor,id,db.decodeComplete(raw,GoalDelivery.Add.class)));
    }

    @PostMapping("/{id}/business")
    public ResponseEntity<?> save(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>24_000)throw new IllegalArgumentException("The business record is too long.");
        return response(business.save(actor,id,db.decodeComplete(raw,GoalBusiness.Save.class)));
    }

    @PostMapping("/{id}/business/decision")
    public ResponseEntity<?> decide(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>2400)throw new IllegalArgumentException("The confirmation reference is too long.");
        return response(business.decide(actor,id,db.decodeComplete(raw,GoalBusiness.Decision.class)));
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<?> denied() {
        return ResponseEntity.status(403).body(Map.of("error","This business record is unavailable."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("error",error.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<?> changed(IllegalStateException error) {
        return ResponseEntity.status(409).body(Map.of("error",error.getMessage()));
    }
}
