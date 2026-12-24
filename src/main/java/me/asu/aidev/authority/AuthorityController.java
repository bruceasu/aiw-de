package me.asu.aidev.authority;

import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;

@RestController
@RequestMapping("/api/r1/authority")
public class AuthorityController {
    private final AuthorityRepository repo;private final AuthorityBoundary boundary;private final AuthorityGrantService grants;
    private final AgentMessageService agentMessages;
    private final AgentIdentityService agentIdentities;
    public AuthorityController(AuthorityRepository repo, AuthorityBoundary boundary, AuthorityGrantService grants,
                               AgentMessageService agentMessages, AgentIdentityService agentIdentities) {
        this.repo=repo;
        this.boundary=boundary;
        this.grants=grants;
        this.agentMessages=agentMessages;
        this.agentIdentities=agentIdentities;
    }
    private String human() { return Objects.requireNonNull(boundary.human(),"Verified account required"); }
    private AuthorityBoundary.Principal principal(HttpServletRequest request) { return (AuthorityBoundary.Principal)request.getAttribute("authorityPrincipal"); }
    public record EnableInput(long generation,String agentBoot) {}
    public record SessionInput(String agentBoot) {}
    public record MessageAckInput(String deliveryToken) {}
    @PostMapping("/sessions") public Object session(HttpServletRequest request,@RequestBody String raw) { return grants.session(principal(request),repo.decode(raw,SessionInput.class).agentBoot()); }
    @GetMapping("/identity") public Object identity(HttpServletRequest request) {
        var actor=principal(request);grants.enabledActor(actor);
        return Map.of("ownerId",actor.owner(),"agentId",actor.worker(),"generation",actor.generation(),"platformInstanceId",repo.jdbc().queryForObject("SELECT instance_id FROM authority_metadata WHERE id=1",String.class));
    }
    /** Authenticated connection metadata only; a disabled process cannot perform actions. */
    @GetMapping("/connection-state") public Object connectionState(HttpServletRequest request) {
        var actor=principal(request);
        String approvalState=boundary.agentApprovalState(actor.worker());
        return Map.of("ownerId",actor.owner(),"agentId",actor.worker(),"generation",actor.generation(),
                "enabled",actor.enabled(),
                "approvalState",approvalState,
                "capabilities",Map.of("ordinaryTasksV1",true,"ownerAuthorityV1",true),
                "platformInstanceId",repo.jdbc().queryForObject("SELECT instance_id FROM authority_metadata WHERE id=1",String.class));
    }
    @PostMapping("/owners/bind") public Object bind() { return Map.of("ownerId",grants.bind(human())); }
    @PostMapping("/agents/invitations") public Object agentInvitation(@RequestBody String raw) {
        return agentIdentities.invitation(repo.decode(raw,AgentIdentityService.InvitationInput.class),human());
    }
    @PostMapping("/agents/pair") public Object pairAgent(HttpServletRequest request,@RequestBody String raw) {
        if(raw.length()>4096) throw new IllegalArgumentException("Pairing request too large");
        return agentIdentities.pair(repo.decode(raw,AgentIdentityService.PairInput.class),request);
    }
    @PostMapping("/agents/local/register") public Object registerLocalAgent(HttpServletRequest request,@RequestBody String raw) {
        if(raw.length()>8192) throw new IllegalArgumentException("Local Agent enrollment request too large");
        return agentIdentities.registerLocal(repo.decode(raw,AgentIdentityService.LocalRegistrationInput.class),request);
    }
    @PostMapping("/agents/{id}/approve-pairing") public Object approvePairing(@PathVariable String id,@RequestBody String raw) {
        if(raw.length()>8192) throw new IllegalArgumentException("Pairing approval request too large");
        return agentIdentities.approvePairing(id,repo.decode(raw,AgentIdentityService.PairingApprovalInput.class),human());
    }
    @PostMapping("/agents/certificate-rotation/request") public Object requestCertificateRotation(HttpServletRequest request) {
        return agentIdentities.requestCertificateRotation(principal(request),request);
    }
    @GetMapping("/agents/{id}/certificate-rotations") public Object certificateRotations(@PathVariable String id) {
        return agentIdentities.certificateRotations(id,human());
    }
    @PostMapping("/agents/{id}/certificate-rotations/{rotationId}/{operation:approve|reject}")
    public Object decideCertificateRotation(@PathVariable String id,@PathVariable String rotationId,@PathVariable String operation) {
        return agentIdentities.decideCertificateRotation(id,rotationId,operation.equals("approve"),human());
    }
    @PostMapping("/agents/{id}/{operation:enable|disable}") public Object enable(@PathVariable String id,@PathVariable String operation,@RequestBody String raw) {
        var input=repo.decode(raw,EnableInput.class);grants.enabled(id,input.generation(),input.agentBoot(),operation.equals("enable"),human());return Map.of("state",operation.equals("enable")?"ENABLED":"DISABLED");
    }
    @PostMapping("/agents/{id}/credential/revoke") public Object revokeAgentCredential(@PathVariable String id) {
        return agentIdentities.revokeCredential(id,human());
    }
    @GetMapping("/action-permissions") public Object taskCapabilities(HttpServletRequest request) {
        var agent=principal(request);
        if(!agent.enabled()) return List.of();
        grants.enabledActor(agent);
        return List.of(Map.of("action","TASK_CREATE","scopeKind","ALL","effectiveState","ENABLED","remaining",Integer.MAX_VALUE));
    }
    @GetMapping("/messages") public Object messages(HttpServletRequest request,@RequestParam(defaultValue="20") int limit) {
        return agentMessages.claim(principal(request),limit);
    }
    @PostMapping("/messages/{id}/ack") public Object acknowledgeMessage(HttpServletRequest request,@PathVariable String id,@RequestBody String raw) {
        return agentMessages.acknowledge(principal(request),id,repo.decode(raw,MessageAckInput.class).deliveryToken());
    }
    @GetMapping("/agents/{id}/messages/dead") public Object deadMessages(@PathVariable String id) {
        return agentMessages.dead(id,human());
    }
    @PostMapping("/agents/{id}/messages/{messageId}/retry") public Object retryDeadMessage(@PathVariable String id,@PathVariable String messageId) {
        grants.identityHuman(human());agentMessages.retryDead(id,messageId,human());return Map.of("state","READY");
    }
    @ExceptionHandler(SecurityException.class) public ResponseEntity<?> denied() { return ResponseEntity.status(403).body(Map.of("code","SCOPE_DENIED","message","Current owner, identity and action authority required")); }
    @ExceptionHandler({IllegalArgumentException.class,NoSuchElementException.class}) public ResponseEntity<?> invalid() { return ResponseEntity.status(422).body(Map.of("code","INVALID_ACTION","message","Invalid or unavailable action input")); }
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<?> conflict() { return ResponseEntity.status(409).body(Map.of("code","STATE_CHANGED","message","Reload authoritative state or query the original request receipt")); }
}
