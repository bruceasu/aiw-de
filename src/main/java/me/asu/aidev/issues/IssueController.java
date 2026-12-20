package me.asu.aidev.issues;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.function.Supplier;
import me.asu.aidev.authority.ActionAdmissionService;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.authority.BusinessActionPermissions;
import me.asu.aidev.issues.Issues.State;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.TaskId;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;

@RestController
public class IssueController {
    public record Comment(String body) {}
    public record Update(UUID requestId, String body, String nextStep, boolean needsDecision) {}
    public record Link(UUID requestId, String taskId) {}
    private record Agent(AuthorityBoundary.Principal principal, String actor) {}
    private record Receipt(String digest, String issue) {}

    private final Issues issues;
    private final WebConsoleSecurityService security;
    private final AuthorityBoundary boundary;
    private final AuthorityRepository repo;
    private final ActionAdmissionService admission;
    private final BusinessActionPermissions permissions;

    public IssueController(Issues issues, WebConsoleSecurityService security, AuthorityBoundary boundary,
                           AuthorityRepository repo, ActionAdmissionService admission, BusinessActionPermissions permissions) {
        this.issues = issues;
        this.security = security;
        this.boundary = boundary;
        this.repo = repo;
        this.admission = admission;
        this.permissions = permissions;
    }

    @GetMapping("/ui/issues")
    public ModelAndView page(HttpSession session) {
        actor(session);
        return new ModelAndView("ui/issues");
    }

    @GetMapping("/api/issues")
    public ResponseEntity<?> list(HttpSession session, @RequestParam State state,
                                  @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page) {
        return response(issues.list(actor(session), state, q, page));
    }

    @GetMapping("/api/issues/{id}")
    public ResponseEntity<?> detail(HttpSession session, @PathVariable String id) {
        return response(issues.detail(actor(session), id));
    }

    @PostMapping("/api/issues")
    public ResponseEntity<?> create(HttpSession session, @RequestBody Issues.Create input) {
        return response(issues.create(actor(session), input));
    }

    @PostMapping("/api/issues/{id}")
    public ResponseEntity<?> change(HttpSession session, @PathVariable String id, @RequestBody Issues.Change input) {
        return response(issues.change(actor(session), id, input));
    }

    @PostMapping("/api/issues/{id}/comments")
    public ResponseEntity<?> comment(HttpSession session, @PathVariable String id, @RequestBody Comment input) {
        return response(issues.comment(actor(session), id, input.body()));
    }

    @PostMapping("/api/issues/{id}/tasks")
    public ResponseEntity<?> link(HttpSession session, @PathVariable String id, @RequestBody Link input) {
        String actor = actor(session);
        issues.link(actor, id, new TaskId(input.taskId()));
        return response(issues.detail(actor, id));
    }

    @GetMapping("/api/r1/authority/issues")
    @Transactional
    public ResponseEntity<?> agentList(HttpServletRequest request, @RequestParam State state,
                                       @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page) {
        return response(issues.list(agent(request).actor(), state, q, page));
    }

    @GetMapping("/api/r1/authority/issues/{id}")
    @Transactional
    public ResponseEntity<?> agentDetail(HttpServletRequest request, @PathVariable String id) {
        return response(issues.detail(agent(request).actor(), id));
    }

    @PostMapping("/api/r1/authority/issues")
    @Transactional
    public ResponseEntity<?> agentCreate(HttpServletRequest request, @RequestBody Issues.Create input) {
        var agent = agent(request);
        return response(write(agent, input.requestId(), "create", input, () -> issues.create(agent.actor(), input).id()));
    }

    @PostMapping("/api/r1/authority/issues/{id}/updates")
    @Transactional
    public ResponseEntity<?> agentUpdate(HttpServletRequest request, @PathVariable String id, @RequestBody Update input) {
        var agent = agent(request);
        return response(write(agent, input.requestId(), "update:"+id, input, () -> {
            issues.secretaryUpdate(agent.actor(), id, input.body(), input.nextStep(), input.needsDecision());
            return id;
        }));
    }

    @PostMapping("/api/r1/authority/issues/{id}/tasks")
    @Transactional
    public ResponseEntity<?> agentLink(HttpServletRequest request, @PathVariable String id, @RequestBody Link input) {
        var agent = agent(request);
        return response(write(agent, input.requestId(), "link:"+id, input, () -> {
            var principal = agent.principal();
            if (repo.jdbc().queryForList("""
                    SELECT task_id FROM agent_task_receipt
                    WHERE instance_id=? AND owner_id=? AND agent_id=? AND task_id=?
                    """, String.class, boundary.instance(), principal.owner(), principal.worker(), input.taskId()).isEmpty())
                throw new NoSuchElementException("找不到此 Agent 创建的任务。");
            issues.link(agent.actor(), id, new TaskId(input.taskId()));
            return id;
        }));
    }

    private Issues.Detail write(Agent agent, UUID request, String target, Object input, Supplier<String> action) {
        if (request == null) throw new IllegalArgumentException("缺少请求编号。");
        var principal = agent.principal();
        String key = request.toString(), digest = AuthorityRepository.hash(target + "\n" + repo.encode(input));
        var seen = repo.jdbc().query("""
                SELECT request_digest,issue_id FROM issue_agent_receipt WHERE owner_id=? AND agent_id=? AND request_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getString(2)), principal.owner(), principal.worker(), key);
        if (!seen.isEmpty()) {
            var receipt = seen.getFirst();
            if (!digest.equals(receipt.digest())) throw new IllegalStateException("相同请求编号已用于另一项内容。");
            return issues.detail(agent.actor(), receipt.issue());
        }
        String issue = action.get();
        permissions.consumeIssueWrite(principal, key, issue);
        repo.jdbc().update("INSERT INTO issue_agent_receipt VALUES (?,?,?,?,?)",
                principal.owner(), principal.worker(), key, digest, issue);
        return issues.detail(agent.actor(), issue);
    }

    private Agent agent(HttpServletRequest request) {
        boundary.lock();
        if (!(request.getAttribute("authorityPrincipal") instanceof AuthorityBoundary.Principal principal)
                || !boundary.processBoot(principal.worker(), request.getHeader("X-AIW-Agent-Boot")))
            throw new SecurityException("当前 Agent 进程未验证。");
        admission.enabled(principal);
        permissions.requireIssueAccess(principal);
        return new Agent(principal, repo.actor(principal.owner()));
    }

    private String actor(HttpSession session) {
        security.requireOperator(session);
        return security.actor(session);
    }

    private static <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @ExceptionHandler({NoSuchElementException.class, SecurityException.class, IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<?> error(RuntimeException error) {
        int status = switch (error) {
            case NoSuchElementException ignored -> 404;
            case SecurityException ignored -> 403;
            case IllegalArgumentException ignored -> 400;
            default -> 409;
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("error", error.getMessage() == null ? "无法处理此 Issue 请求。" : error.getMessage()));
    }
}
