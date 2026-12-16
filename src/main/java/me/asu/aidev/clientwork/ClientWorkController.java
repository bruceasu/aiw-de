package me.asu.aidev.clientwork;

import jakarta.servlet.http.HttpSession;
import java.util.Map;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Human console only. No business fields on the goal, employee or secretary protocols. */
@RestController

public class ClientWorkController {
    private final ClientWork business;
    private final WebConsoleSecurityService security;
    private final AuthorityRepository db;

    public ClientWorkController(ClientWork business,WebConsoleSecurityService security,AuthorityRepository db) {
        this.business=business;this.security=security;this.db=db;
    }

    private String actor(HttpSession session) {
        security.requireOperator(session);
        return security.actor(session);
    }

    private <T> ResponseEntity<T> response(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    @GetMapping("/ui/client-work")
    public org.springframework.web.servlet.ModelAndView page(HttpSession session) {
        actor(session);
        return new org.springframework.web.servlet.ModelAndView("ui/client-work");
    }

    @PostMapping("/api/client-work")
    public ResponseEntity<?> create(HttpSession session,@RequestBody ClientWork.Create input) {
        return response(business.create(actor(session),input));
    }

    @PostMapping("/api/client-work/{id}/task")
    public ResponseEntity<?> link(HttpSession session,@PathVariable String id,@RequestBody ClientWork.Link input) {
        return response(business.link(actor(session),id,input));
    }

    @GetMapping("/api/client-work")
    public ResponseEntity<?> items(HttpSession session,@RequestParam(defaultValue="false") boolean paused,
                                   @RequestParam(defaultValue="0") int page) {
        return response(business.list(actor(session),paused,page));
    }

    @GetMapping("/api/client-work/{id}")
    public ResponseEntity<?> detail(HttpSession session,@PathVariable String id) {
        return response(business.read(actor(session),id));
    }

    @GetMapping("/api/client-work/{id}/history")
    public ResponseEntity<?> history(HttpSession session,@PathVariable String id,@RequestParam(defaultValue="0") int page) {
        return response(business.history(actor(session),id,page));
    }

    @GetMapping("/api/client-work/{id}/delivery")
    public ResponseEntity<?> delivery(HttpSession session,@PathVariable String id) {
        return response(business.delivery(actor(session),id));
    }

    @GetMapping("/api/client-work/{id}/economics")
    public ResponseEntity<?> economics(HttpSession session,@PathVariable String id) {
        return response(business.economics(actor(session),id));
    }

    @PostMapping("/api/client-work/{id}/delivery")
    public ResponseEntity<?> recordDelivery(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>12_000)throw new IllegalArgumentException("The delivery record is too long.");
        return response(business.recordDelivery(actor,id,db.decodeComplete(raw,ClientDelivery.Add.class)));
    }

    @PostMapping("/api/client-work/{id}")
    public ResponseEntity<?> save(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>24_000)throw new IllegalArgumentException("The business record is too long.");
        return response(business.save(actor,id,db.decodeComplete(raw,ClientWork.Save.class)));
    }

    @PostMapping("/api/client-work/{id}/decision")
    public ResponseEntity<?> decide(HttpSession session,@PathVariable String id,@RequestBody String raw) {
        String actor=actor(session);
        if(raw.length()>2400)throw new IllegalArgumentException("The confirmation reference is too long.");
        return response(business.decide(actor,id,db.decodeComplete(raw,ClientWork.Decision.class)));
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
