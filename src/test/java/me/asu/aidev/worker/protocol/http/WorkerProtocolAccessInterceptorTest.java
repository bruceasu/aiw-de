package me.asu.aidev.worker.protocol.http;

import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.WorkerAccess;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class WorkerProtocolAccessInterceptorTest {
    @Test
    void directLocalWorkerCanConnectWithoutCredential() throws Exception {
        var access = mock(WorkerAccess.class);
        var boundary = mock(AuthorityBoundary.class);
        var interceptor = new WorkerProtocolAccessInterceptor(access, boundary, localSecurity());

        assertThat(interceptor.preHandle(loopbackRequest(), new MockHttpServletResponse(), new Object())).isTrue();
        verify(boundary).workerIdentity("*");
        verifyNoInteractions(access);
    }

    @Test
    void browserAndForwardedRequestsCannotUseLocalWorkerTrust() throws Exception {
        var boundary = mock(AuthorityBoundary.class);
        var interceptor = new WorkerProtocolAccessInterceptor(mock(WorkerAccess.class), boundary, localSecurity());
        for (String header : new String[]{"Sec-Fetch-Site", "Origin", "Forwarded"}) {
            var request = loopbackRequest();
            request.addHeader(header, "http://127.0.0.1");
            var response = new MockHttpServletResponse();
            assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
            assertThat(response.getStatus()).isEqualTo(401);
        }
        verifyNoInteractions(boundary);
    }

    private WebConsoleSecurityService localSecurity() {
        var security = new WebConsoleSecurityService("admin", "");
        ReflectionTestUtils.setField(security, "bindAddress", "127.0.0.1");
        return security;
    }

    private MockHttpServletRequest loopbackRequest() {
        var request = new MockHttpServletRequest("POST", "/api/r1/worker-protocol/v1/workers/register");
        request.setRemoteAddr("127.0.0.1");
        request.setServerName("127.0.0.1");
        return request;
    }
}
