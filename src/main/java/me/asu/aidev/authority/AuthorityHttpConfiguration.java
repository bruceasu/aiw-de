package me.asu.aidev.authority;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import me.asu.aidev.webconsole.security.WebConsoleApiRoutes;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService.ActingSecretary;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class AuthorityHttpConfiguration implements WebMvcConfigurer {
    private static final String ROOT = "/api/r1/authority";
    private static final Set<String> READ_METHODS = Set.of("GET","HEAD","OPTIONS");
    private static final Set<String> MACHINE_READS = Set.of("/connection-state","/identity","/action-permissions","/messages");
    private final AuthorityBoundary boundary;
    private final WebConsoleSecurityService security;
    private final AgentTransportSecurity transport;
    private final AuthorityGrantService grants;
    private final AuthorityRepository repo;

    public AuthorityHttpConfiguration(AuthorityBoundary boundary, WebConsoleSecurityService security,
                                      AgentTransportSecurity transport, AuthorityGrantService grants, AuthorityRepository repo) {
        this.boundary=boundary;
        this.security=security;
        this.transport=transport;
        this.grants=grants;
        this.repo=repo;
    }

    private static boolean machineRoute(String method,String operation) {
        return method.equals("GET") && (MACHINE_READS.contains(operation) || operation.matches("/tasks/(task-|by-request/)[0-9a-f-]{36}"))
                || method.equals("POST") && (Set.of("/sessions","/tasks","/agents/certificate-rotation/request").contains(operation)
                || operation.matches("/messages/[0-9a-f-]{36}/ack"));
    }

    private static boolean accountRoute(String method,String operation) {
        if(method.equals("GET")) return operation.matches("/agents/[^/]+/(messages/dead|certificate-rotations)")
                || operation.matches("/execution-tasks/[^/]+/recovery");
        return method.equals("POST") && (Set.of("/owners/bind","/agents/invitations",
                    "/execution-effects/reconcile").contains(operation)
                || operation.matches("/agents/[^/]+/(approve-pairing|enable|disable|credential/revoke|certificate-rotations/[^/]+/(approve|reject)|messages/[^/]+/retry)")
                || operation.matches("/execution-policies/[^/]+/(pause|resume|revoke)")
                || operation.matches("/execution-tasks/[^/]+/stopped")
                || operation.matches("/execution-configurations/(assets|candidates|propose|state|reconcile-plan)")
                || operation.matches("/execution-runs/(read|command|receipt)")
                || operation.matches("/execution-tool-approvals/(read|decide)")
                || operation.matches("/agent-factory/(state|manager-runtime|catalog-context|models)")
                || operation.matches("/questions/(read|reply|inbox)"));
    }

    private AuthorityBoundary.Principal authenticate(HttpServletRequest request, boolean handshake) {
        String authorization=request.getHeader("Authorization");
        if(authorization==null || !authorization.startsWith("Bearer ")) throw new SecurityException("Secretary credential required");
        String agent=request.getHeader("X-AIW-Agent");
        var principal=boundary.authenticate(agent,authorization.substring(7));
        transport.authenticate(request,agent,handshake);
        return principal;
    }

    private boolean machine(HttpServletRequest request,HttpServletResponse response,String operation) throws java.io.IOException {
        boolean session=operation.equals("/sessions");
        AuthorityBoundary.Principal principal;
        try {
            principal=authenticate(request,session || operation.equals("/agents/certificate-rotation/request"));
            if(!session && !boundary.processBoot(principal.worker(),request.getHeader("X-AIW-Agent-Boot")))
                throw new SecurityException("Current Secretary process required");
        } catch(SecurityException failure) {
            response.sendError(401,"Invalid Secretary credential or process session");
            return false;
        }
        String state=boundary.agentApprovalState(principal.worker());
        if(!"APPROVED".equals(state) && !("PENDING".equals(state) && (session || operation.equals("/connection-state")))) {
            response.sendError(403,"Secretary pairing approval required");
            return false;
        }
        request.setAttribute("authorityPrincipal",principal);
        return true;
    }

    private boolean delegatedAccount(HttpServletRequest request,HttpServletResponse response) throws java.io.IOException {
        AuthorityBoundary.Principal principal;
        try {
            principal=authenticate(request,false);
            if(!boundary.processBoot(principal.worker(),request.getHeader("X-AIW-Agent-Boot")))
                throw new SecurityException("Current Secretary process required");
        } catch(SecurityException failure) {
            response.sendError(401,"Invalid Secretary credential or process session");
            return false;
        }
        try {
            String actor=grants.enabledActor(principal);
            request.setAttribute(ActingSecretary.class.getName(),new ActingSecretary(actor,principal.worker()));
            boundary.human(actor);
            return true;
        } catch(SecurityException failure) {
            response.sendError(403,"Secretary pairing is disabled or its account has changed");
            return false;
        }
    }

    private boolean browserAccount(HttpServletRequest request,HttpServletResponse response) throws java.io.IOException {
        if(!security.localOnly()&&!request.isSecure()&&!WebConsoleSecurityService.loopback(request.getRemoteAddr())) {
            response.sendError(403,"Remote console access requires HTTPS");return false;
        }
        var session=request.getSession(true);
        security.localLogin(request,session);
        if(!security.signedIn(session)) {
            response.sendError(401,"Configured account authentication required");return false;
        }
        if(!READ_METHODS.contains(request.getMethod())) {
            String csrf=request.getHeader("X-CSRF-Token");
            if(csrf==null) csrf=request.getParameter("_csrf");
            if(!security.validCsrf(session,csrf)) {
                response.sendError(403,"Current browser CSRF token required");return false;
            }
        }
        boundary.human(security.actor(session));
        return true;
    }

    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) throws Exception {
                String path=WebConsoleApiRoutes.path(request),method=request.getMethod();
                if(path.startsWith(ROOT+"/")) {
                    String operation=path.substring(ROOT.length());
                    if(method.equals("POST") && Set.of("/agents/pair","/agents/local/register").contains(operation)) return true;
                    if(machineRoute(method,operation)) return machine(request,response,operation);
                    if(!accountRoute(method,operation)) {
                        response.sendError(404,"Authority route not found");
                        return false;
                    }
                    if(request.getHeader("X-AIW-Agent")==null) return browserAccount(request,response);
                    // Pairing and credential management require the user's account authentication.
                    if(operation.startsWith("/agents/")) {
                        response.sendError(403,"Direct account authentication required for pairing management");
                        return false;
                    }
                    return delegatedAccount(request,response);
                }
                return request.getHeader("X-AIW-Agent")==null || delegatedAccount(request,response);
            }

            @Override public void afterCompletion(HttpServletRequest request,HttpServletResponse response,Object handler,Exception error) {
                boundary.human(null);
                Object actor=request.getAttribute(ActingSecretary.class.getName());
                String path=WebConsoleApiRoutes.path(request);
                if(actor instanceof ActingSecretary secretary && !READ_METHODS.contains(request.getMethod())
                        && !path.matches(".*/(read|state|progress|inbox|models|catalog-context|receipt|recovery)$"))
                    repo.auditAsSecretary(secretary.actor(),secretary.agentId(),path.substring(0,Math.min(1024,path.length())),
                            null,"SECRETARY_API_REQUEST",request.getMethod()+" "+response.getStatus());
            }
        }).addPathPatterns("/api/r1/**","/api/tasks","/api/tasks/**","/api/skills","/api/skills/**",
                "/api/client-work","/api/client-work/**").excludePathPatterns("/api/r1/worker-protocol/**").order(-150);
    }
}
