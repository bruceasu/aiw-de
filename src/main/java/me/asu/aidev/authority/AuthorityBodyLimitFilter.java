package me.asu.aidev.authority;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class AuthorityBodyLimitFilter extends OncePerRequestFilter {
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        String path=request.getRequestURI().substring(request.getContextPath().length());
        boolean run=path.matches("/api/r1/worker-protocol/v1/tasks/[^/]+/execution-run/(availability|open|events|control|seal)");
        boolean machine=run || path.matches("/api/r1/worker-protocol/v1/tasks/[^/]+/(execution-context/read|operations/.*|yield/.*|questions/.*|model-usage/.*|price-repair/.*|delivery)")
                || path.matches("/api/r1/worker-protocol/v1/workers/[^/]+/configuration");
        if((!path.startsWith("/api/r1/authority/") && !machine) || !request.getMethod().equals("POST")) { chain.doFilter(request,response);return; }
        boolean repairResult=path.matches("/api/r1/worker-protocol/v1/tasks/[^/]+/price-repair/result");
        boolean imageReply=path.matches("/api/r1/authority/(questions/reply|question-replies|permission-actions/prepare|discussions/[^/]+/replies|goal-proposals/[^/]+/answer|task-delegations)");
        boolean workbenchImages=path.equals("/api/r1/authority/execution-configurations/candidates")&&"workbench".equals(request.getParameter("kind"));
        int limit=imageReply||workbenchImages?800_000:repairResult?2_800_000:run?65536:machine?131072:32768;
        byte[] bytes=request.getInputStream().readNBytes(limit+1);
        if(bytes.length>limit) { response.sendError(413,"Platform action exceeds its body limit");return; }
        var wrapped=new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var input=new ByteArrayInputStream(bytes);
                return new ServletInputStream() {
                    @Override public int read() { return input.read(); }
                    @Override public boolean isFinished() { return input.available()==0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous bounded action bodies only"); }
                };
            }
            @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(),java.nio.charset.StandardCharsets.UTF_8)); }
        };
        chain.doFilter(wrapped,response);
    }
}
