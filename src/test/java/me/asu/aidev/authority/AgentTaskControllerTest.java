package me.asu.aidev.authority;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.domain.CompletionVerdict;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.webconsole.security.WebConsoleSecurityInterceptor;
import jakarta.servlet.http.HttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import me.asu.aidev.work.application.DependencyResolver;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.jdbc.JdbcTaskDependencyRepository;
import me.asu.aidev.work.jdbc.JdbcWorkTaskRepository;
import me.asu.aidev.work.jdbc.WorkDatabaseDialect;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentTaskControllerTest {
    private static final String PATH = "/api/r1/authority/tasks";
    private static final String AGENT = "secretary-one";

    @TempDir Path directory;
    private JdbcTemplate jdbc;
    private AuthorityRepository repo;
    private ExecutionAttemptRepository attempts;
    private WorkTaskService work;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var source = new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve("agent-tasks.db")+"?foreign_keys=on&busy_timeout=5000");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(source);
        jdbc = new JdbcTemplate(source);
        repo = new AuthorityRepository(jdbc);
        var boundary = new AuthorityBoundary(repo);
        var security = new WebConsoleSecurityService("admin","");
        ReflectionTestUtils.setField(security,"bindAddress","127.0.0.1");
        var grants = new AuthorityGrantService(repo,boundary,security);
        var tx = new DataSourceTransactionManager(source);
        new TransactionTemplate(tx).executeWithoutResult(status -> boundary.instance());
        var tasks = new JdbcWorkTaskRepository(jdbc, source, mock(WorkDatabaseDialect.class));
        var dependencies = new JdbcTaskDependencyRepository(jdbc);
        work = spy(new WorkTaskService(tasks, dependencies, new DependencyResolver(tasks, dependencies)));
        attempts = mock(ExecutionAttemptRepository.class);
        var controller = new AgentTaskController(repo, boundary, grants, work, tasks, attempts);
        var proxy = new ProxyFactory(controller);
        proxy.setProxyTargetClass(true);
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(tx);
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(advice);

        class Routes extends InterceptorRegistry {
            MappedInterceptor authority() { return (MappedInterceptor) getInterceptors().getFirst(); }
        }
        var routes = new Routes();
        new AuthorityHttpConfiguration(boundary, security, new AgentTransportSecurity(repo, true), grants, repo).addInterceptors(routes);
        var connection = new AuthorityController(repo, boundary, grants, null,
                new AgentIdentityService(repo,boundary,grants,new AgentTransportSecurity(repo,true)));
        var console = new WebConsoleSecurityInterceptor(security);
        console.setAuthorityBoundary(boundary);
        mvc = MockMvcBuilders.standaloneSetup(proxy.getProxy(), connection, new OwnerEndpoint(security))
                .addInterceptors(routes.authority()).addMappedInterceptors(new String[]{"/api/tasks/**"},console).build();

        jdbc.update("INSERT INTO authority_owner VALUES ('owner', 'web:admin'), ('other', 'web:other')");
        for (String agent : new String[]{AGENT, "same-owner", "other-owner"}) {
            jdbc.update("""
                    INSERT INTO authority_identity(worker_id, owner_id, key_hash, generation, status, changed_by,
                        changed_ms, worker_boot, connection_profile)
                    VALUES (?,?,?,1,'ENABLED','test',0,?,'LOCAL')
                    """, agent, agent.equals("other-owner") ? "other" : "owner", AuthorityRepository.hash(credential(agent)),
                    boot(agent));
        }
    }

    @Test
    void replayAfterLostResponseUsesOneTaskAndOneAuditEventAcrossConcurrentRequests() throws Exception {
        String requestId = UUID.randomUUID().toString();
        var begin = new CountDownLatch(1);
        String taskId;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { begin.await(); return create(AGENT, requestId, "Summarize the selected notes."); });
            var second = pool.submit(() -> { begin.await(); return create(AGENT, requestId, "Summarize the selected notes."); });
            begin.countDown();
            taskId = first.get(10, TimeUnit.SECONDS).taskId();
            assertThat(second.get(10, TimeUnit.SECONDS).taskId()).isEqualTo(taskId);
        }
        mvc.perform(auth(get(PATH+"/by-request/"+requestId), AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(taskId)).andExpect(jsonPath("$.state").value("READY"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM agent_task_receipt", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authority_audit WHERE event='SECRETARY_TASK_CREATED'",Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForMap("SELECT subject_type, subject_id, repository_ref FROM work_task WHERE id=?", taskId))
                .containsEntry("subject_type", "user-task").containsEntry("subject_id", "web:admin").containsEntry("repository_ref", null);

        mvc.perform(submit(AGENT, requestId, "Different text")).andExpect(status().isConflict());
        assertThat(create(AGENT, requestId, "Summarize the selected notes.").taskId()).isEqualTo(taskId);
        jdbc.update("UPDATE work_task SET state='COMPLETED', version=2 WHERE id=?", taskId);
        when(attempts.findCompletionReport(new TaskId(taskId)))
                .thenReturn(java.util.Optional.of(new CompletionReport(CompletionVerdict.PASS, "Summary ready")));
        mvc.perform(auth(get(PATH+"/"+taskId), AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("COMPLETED")).andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.summary").value("Summary ready"));
        for (String outsider : new String[]{"same-owner", "other-owner"}) {
            mvc.perform(auth(get(PATH+"/"+taskId), outsider)).andExpect(outsider.equals("same-owner")?status().isNotFound():status().isForbidden());
            mvc.perform(auth(get(PATH+"/by-request/"+requestId), outsider)).andExpect(outsider.equals("same-owner")?status().isNotFound():status().isForbidden());
        }
    }

    @Test
    void rejectsUnauthenticatedStaleAndOutOfScopeRequests() throws Exception {
        String requestId = UUID.randomUUID().toString();
        mvc.perform(auth(get("/api/r1/authority/connection-state"), AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.capabilities.ordinaryTasksV1").value(true));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(auth(post(PATH), AGENT).contentType(MediaType.APPLICATION_JSON).content(repo.encode(Map.of(
                "requestId", requestId, "instruction", "Write a report", "workspace", "private"))))
                .andExpect(status().isUnprocessableContent());
        jdbc.update("UPDATE authority_identity SET worker_boot='new-boot' WHERE worker_id=?", AGENT);
        mvc.perform(submit(AGENT, requestId, "Stale boot")).andExpect(status().isUnauthorized());
        jdbc.update("UPDATE authority_identity SET worker_boot=?, status='DISABLED' WHERE worker_id=?", boot(AGENT), AGENT);
        mvc.perform(submit(AGENT, requestId, "Disabled Agent")).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authority_audit WHERE event='SECRETARY_TASK_CREATED'",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Long.class)).isZero();
    }

    @Test
    void rollsBackTaskAndAuditIfCreationFailsBeforeReceipt() throws Exception {
        String requestId = UUID.randomUUID().toString();
        doAnswer(call -> {
            call.callRealMethod();
            throw new TransientDataAccessResourceException("Forced failure after task insertion");
        }).when(work).create(any());
        mvc.perform(submit(AGENT, requestId, "Try again with the same ID")).andExpect(status().isServiceUnavailable());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authority_audit WHERE event='SECRETARY_TASK_CREATED'",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Long.class)).isZero();
        mvc.perform(auth(get(PATH+"/by-request/"+requestId), AGENT)).andExpect(status().isNotFound());
        doCallRealMethod().when(work).create(any());
        assertThat(create(AGENT, requestId, "Try again with the same ID").state().name()).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM authority_audit WHERE event='SECRETARY_TASK_CREATED'",Long.class)).isEqualTo(1L);
    }

    @Test
    void ordinaryAccountApisUseTheBoundOwnerWithoutMintingAConsoleLogin() throws Exception {
        mvc.perform(auth(post("/api/tasks/owner-probe"),AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.actor").value("web:admin"))
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(cookie().doesNotExist("JSESSIONID"));
        assertThat(jdbc.queryForMap("SELECT actor,secretary_id FROM authority_audit WHERE event='SECRETARY_API_REQUEST'"))
                .containsEntry("actor","web:admin").containsEntry("secretary_id",AGENT);
        mvc.perform(auth(post("/api/tasks/owner-probe"),"other-owner")).andExpect(status().isForbidden());
        mvc.perform(auth(post("/api/r1/authority/agents/invitations"),AGENT)).andExpect(status().isForbidden());
        jdbc.update("UPDATE authority_identity SET status='DISABLED' WHERE worker_id=?",AGENT);
        mvc.perform(auth(post("/api/tasks/owner-probe"),AGENT)).andExpect(status().isForbidden());
    }

    @Test
    void aRegisteredButUnconfirmedSecretaryCannotUseAccountApis() throws Exception {
        jdbc.update("UPDATE authority_identity SET status='PENDING' WHERE worker_id=?",AGENT);
        mvc.perform(auth(get("/api/r1/authority/connection-state"),AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.approvalState").value("PENDING"));
        mvc.perform(auth(post("/api/tasks/owner-probe"),AGENT)).andExpect(status().isForbidden());
        mvc.perform(submit(AGENT,UUID.randomUUID().toString(),"Pending task")).andExpect(status().isForbidden());

        var browser=new org.springframework.mock.web.MockHttpSession();
        browser.setAttribute(WebConsoleSecurityService.SESSION_AUTHENTICATED,true);
        browser.setAttribute(WebConsoleSecurityService.SESSION_USERNAME,"admin");
        browser.setAttribute(WebConsoleSecurityService.SESSION_CSRF,"session-csrf");
        mvc.perform(post("/api/r1/authority/agents/"+AGENT+"/approve-pairing").session(browser)
                .header("X-CSRF-Token","session-csrf").contentType(MediaType.APPLICATION_JSON)
                .content(repo.encode(Map.of("generation",1,"agentBoot",boot(AGENT)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("APPROVED_ENABLED"));
        mvc.perform(auth(post("/api/tasks/owner-probe"),AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.actor").value("web:admin"));
    }

    @RestController
    static class OwnerEndpoint {
        private final WebConsoleSecurityService security;
        OwnerEndpoint(WebConsoleSecurityService security) {this.security=security;}
        @PostMapping("/api/tasks/owner-probe") public Map<String,String> actor(HttpSession session) {
            return Map.of("actor",security.actor(session),"role",security.role(session).name());
        }
    }

    private AgentTaskController.View create(String agent, String requestId, String text) throws Exception {
        return repo.decode(mvc.perform(submit(agent, requestId, text)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), AgentTaskController.View.class);
    }

    private MockHttpServletRequestBuilder submit(String agent, String requestId, String text) {
        return auth(post(PATH), agent).contentType(MediaType.APPLICATION_JSON)
                .content(repo.encode(Map.of("requestId", requestId, "instruction", text)));
    }

    private static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String agent) {
        return request.header("Authorization", "Bearer "+credential(agent))
                .header("X-AIW-Agent", agent).header("X-AIW-Agent-Boot", boot(agent));
    }

    private static String credential(String agent) { return "test-credential-"+agent; }
    private static String boot(String agent) { return "test-boot-"+agent; }
}
