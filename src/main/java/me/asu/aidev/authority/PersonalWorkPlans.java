package me.asu.aidev.authority;

import java.nio.charset.StandardCharsets;
import java.util.*;
import me.asu.aidev.work.history.HistoricalPlans;
import me.asu.aidev.work.history.WorkflowPlan;
import me.asu.aidev.work.history.WorkflowPlanSpec;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Personal machines may create owned drafts, never confirm them or grant execution. */
@Service
public class PersonalWorkPlans {
    public record Input(String requestId, String title, String body) {
        public Input {
            if (requestId == null || !UUID.fromString(requestId).toString().equals(requestId)
                    || title == null || title.isBlank() || title.length() > 200
                    || body == null || body.length() > 16000 || (title + body).indexOf('\0') >= 0)
                throw new IllegalArgumentException("Bounded selected personal work required");
        }
    }
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final ActionAdmissionService admission;
    private final HistoricalPlans plans;

    public PersonalWorkPlans(AuthorityRepository repo, AuthorityBoundary boundary,
            ActionAdmissionService admission, HistoricalPlans plans) {
        this.repo = repo; this.boundary = boundary; this.admission = admission; this.plans = plans;
    }
    private String requestKey(AuthorityBoundary.Principal principal, String requestId) {
        if (!UUID.fromString(requestId).toString().equals(requestId)) throw new IllegalArgumentException("Canonical request ID required");
        return "personal-work:" + principal.worker() + ":" + requestId;
    }
    private void authenticate(AuthorityBoundary.Principal principal, String boot) {
        admission.enabled(principal);
        if (!boundary.processBoot(principal.worker(), boot)) throw new SecurityException("Current personal process required");
    }
    @Transactional
    public Map<String, Object> read(AuthorityBoundary.Principal principal, String boot, String requestId) {
        boundary.lock(); authenticate(principal, boot);
        String actor = repo.actor(principal.owner());
        String id = "FP-" + UUID.nameUUIDFromBytes((actor + "\n" + requestKey(principal, requestId)).getBytes(StandardCharsets.UTF_8));
        // Read only this owner's deterministically created draft, not arbitrary Plan IDs.
        if (repo.jdbc().queryForObject("SELECT COUNT(*) FROM flexible_workflow_plan WHERE id=? AND created_by=?", Long.class, id, actor) != 1)
            throw new NoSuchElementException("Personal Plan not found");
        return receipt(principal, requestId, plans.get(id));
    }
    private Map<String, Object> receipt(AuthorityBoundary.Principal principal, String requestId, WorkflowPlan plan) {
        return Map.of("requestId", requestId, "ownerId", principal.owner(), "agentId", principal.worker(),
                "platformInstanceId", boundary.instance(), "planId", plan.id(), "state", plan.state().name(),
                "version", plan.version(), "creationGrantsExecution", false);
    }
}
