package me.asu.aidev.authority;

import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Read-only access to requests submitted before ordinary Agent Tasks. */
@RestController
@RequestMapping("/api/r1/authority/task-delegations")
public class WorkflowDelegationController {
    private final AuthorityBoundary boundary;
    private final ActionAdmissionService admission;
    private final TaskDelegationHistory history;
    public WorkflowDelegationController(AuthorityBoundary boundary, ActionAdmissionService admission,
                                        TaskDelegationHistory history) {
        this.boundary = boundary;
        this.admission = admission;
        this.history = history;
    }
    private AuthorityBoundary.Principal authenticate(HttpServletRequest request) {
        boundary.lock();var agent=(AuthorityBoundary.Principal)request.getAttribute("authorityPrincipal");
        if(agent==null)throw new SecurityException("Authenticated Agent required");
        admission.enabled(agent);
        if(!boundary.processBoot(agent.worker(),request.getHeader("X-AIW-Agent-Boot")))throw new SecurityException("Current Agent process required");
        return agent;
    }
    @GetMapping("/{id}") @Transactional public Object read(HttpServletRequest request,@PathVariable String id) {
        var agent=authenticate(request);return history.delegation(agent,id);
    }
    @ExceptionHandler(SecurityException.class) public ResponseEntity<?> denied() {return ResponseEntity.status(403).body(Map.of("code","TASK_DELEGATION_DENIED"));}
    @ExceptionHandler(NoSuchElementException.class) public ResponseEntity<?> missing() {return ResponseEntity.status(404).body(Map.of("code","TASK_DELEGATION_NOT_FOUND"));}
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid() {return ResponseEntity.unprocessableContent().body(Map.of("code","TASK_DELEGATION_INVALID"));}
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<?> changed() {return ResponseEntity.status(409).body(Map.of("code","TASK_DELEGATION_CHANGED"));}
}
