package me.asu.aidev.software;

import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import me.asu.aidev.authority.*;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

@Controller
public class SoftwareDevelopmentController {
    public record Read(String ownerId,String planId) {}
    private final AuthorityRepository repo;private final GoalProposals goals;private final SoftwareDelivery delivery;
    private final SecretaryWishes secretaryWishes;
    public SoftwareDevelopmentController(AuthorityRepository repo,GoalProposals goals,SoftwareDelivery delivery,SecretaryWishes secretaryWishes){this.repo=repo;this.goals=goals;this.delivery=delivery;this.secretaryWishes=secretaryWishes;}
    private <T> T read(String raw,Class<T> type){if(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>(type==SecretaryWishes.Answer.class?800000:32768))throw new IllegalArgumentException("Selected envelope limit");return repo.decode(raw,type);}
    @PostMapping("/api/r1/authority/goal-proposals") @ResponseBody public Object propose(HttpServletRequest request,@RequestBody String raw) {
        var input=read(raw,GoalProposals.Proposal.class);
        if(input==null)throw new IllegalArgumentException("Wish proposal required.");
        return goals.submit(principal(request),request.getHeader("X-AIW-Agent-Boot"),input);
    }
    @PostMapping("/api/r1/authority/goal-proposals/{id}/attachment-chunks") @ResponseBody public Object wishAttachmentChunk(HttpServletRequest request,@PathVariable String id,@RequestBody String raw) {
        return goals.chunk(principal(request),request.getHeader("X-AIW-Agent-Boot"),id,read(raw,GoalProposals.Chunk.class));
    }
    @GetMapping("/api/r1/authority/goal-proposals/{id}") @ResponseBody public Object receipt(HttpServletRequest request,@PathVariable String id){return goals.receipt((AuthorityBoundary.Principal)request.getAttribute("authorityPrincipal"),request.getHeader("X-AIW-Agent-Boot"),id);}
    @GetMapping("/api/r1/authority/goal-proposals/{id}/progress") @ResponseBody public Object wishProgress(HttpServletRequest request,@PathVariable String id){
        return secretaryWishes.progress(principal(request),request.getHeader("X-AIW-Agent-Boot"),id);
    }
    @PostMapping("/api/r1/authority/goal-proposals/{id}/review") @ResponseBody public Object wishReview(HttpServletRequest request,@PathVariable String id,@RequestBody String raw){
        return secretaryWishes.review(principal(request),request.getHeader("X-AIW-Agent-Boot"),id,read(raw,SecretaryWishes.Review.class));
    }
    @PostMapping("/api/r1/authority/goal-proposals/{id}/answer") @ResponseBody public Object wishAnswer(HttpServletRequest request,@PathVariable String id,@RequestBody String raw){
        return secretaryWishes.answer(principal(request),request.getHeader("X-AIW-Agent-Boot"),id,read(raw,SecretaryWishes.Answer.class));
    }
    @GetMapping("/api/r1/authority/goal-proposals/{id}/assignment") @ResponseBody public Object wishAssignment(HttpServletRequest request,@PathVariable String id){
        return secretaryWishes.assignment(principal(request),request.getHeader("X-AIW-Agent-Boot"),id);
    }
    @PostMapping("/api/r1/authority/goal-proposals/{id}/assign") @ResponseBody public Object wishAssign(HttpServletRequest request,@PathVariable String id,@RequestBody String raw){
        return secretaryWishes.assign(principal(request),request.getHeader("X-AIW-Agent-Boot"),id,read(raw,SecretaryWishes.Assign.class));
    }
    private AuthorityBoundary.Principal principal(HttpServletRequest request){return (AuthorityBoundary.Principal)request.getAttribute("authorityPrincipal");}
    @PostMapping("/api/r1/authority/software-development/read") @ResponseBody public Object progress(@RequestBody String raw){var r=read(raw,Read.class);return delivery.read(r.ownerId(),r.planId());}
    @ExceptionHandler(SecurityException.class) @ResponseBody public ResponseEntity<?> denied(){return ResponseEntity.status(403).body(Map.of("code","SOFTWARE_SCOPE_DENIED"));}
    @ExceptionHandler(org.springframework.dao.EmptyResultDataAccessException.class) @ResponseBody public ResponseEntity<?> missing(){return ResponseEntity.status(404).body(Map.of("code","SOFTWARE_RECORD_NOT_FOUND","replayAllowed",false));}
    @ExceptionHandler({IllegalArgumentException.class,NoSuchElementException.class}) @ResponseBody public ResponseEntity<?> invalid(){return ResponseEntity.unprocessableContent().body(Map.of("code","SOFTWARE_INVALID_INPUT"));}
    @ExceptionHandler(IllegalStateException.class) @ResponseBody public ResponseEntity<?> changed(){return ResponseEntity.status(409).body(Map.of("code","SOFTWARE_STATE_CHANGED","replayAllowed",false));}
}
