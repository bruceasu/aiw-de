package me.asu.aidev.authority;

import java.util.Objects;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** Human-only management surface for pairing Agents and approving certificate changes. */
@Controller
public class AgentPageController {
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final WebConsoleSecurityService security;

    public AgentPageController(AuthorityRepository repo, AuthorityBoundary boundary, WebConsoleSecurityService security) {
        this.repo = repo;
        this.boundary = boundary;
        this.security = security;
    }

    @GetMapping("/ui/agents")
    public String agents(Model model) {
        String actor = Objects.requireNonNull(boundary.human(), "Authenticated human required");
        if (security.currentDelegationAuthority(actor, "A05").isBlank()
                && security.currentDelegationAuthority(actor, "A11_APPROVE").isBlank())
            throw new SecurityException("Current identified human role required");
        var identities = repo.jdbc().queryForList("""
                SELECT i.worker_id AS agent_id,i.owner_id,i.status,i.connection_profile,i.client_cert_sha256,
                       i.generation,i.worker_boot
                FROM authority_identity i JOIN authority_owner o ON o.id=i.owner_id
                WHERE o.actor=? ORDER BY i.worker_id
                """, actor);
        identities.forEach(row -> {
            String status=(String)row.get("status");
            row.put("approval_state",AuthorityBoundary.approvalState(status));
            row.put("enabled","ENABLED".equals(status));
            row.put("revoked","REVOKED".equals(status));
        });
        model.addAttribute("agents", identities);
        return "ui/agents";
    }
}
