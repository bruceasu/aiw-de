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
import org.springframework.beans.factory.ObjectProvider;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentTaskControllerTest {
    private static final String PATH = "/api/r1/authority/tasks";
    private static final String AGENT = "secretary-one";

    @TempDir Path directory;
    private JdbcTemplate jdbc;
    private AuthorityRepository repo;
    private BusinessActionPermissions permissions;
    private TransactionTemplate transaction;
    private ExecutionAttemptRepository attempts;
    private WorkTaskService work;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var source = new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve("agent-tasks.db")+"?foreign_keys=on&busy_timeout=5000");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql"),
                new ClassPathResource("db/migration/V5__agent_task_receipt.sql"),
                new ClassPathResource("db/migration/V6__issue_inbox.sql")).execute(source);
        jdbc = new JdbcTemplate(source);
        repo = new AuthorityRepository(jdbc);
        var boundary = new AuthorityBoundary(repo);
        var grants = mock(AuthorityGrantService.class);
        var security = mock(WebConsoleSecurityService.class);
        when(security.currentDelegationAuthority(anyString(), anyString())).thenReturn("operator-version");
        var tx = new DataSourceTransactionManager(source);
        transaction = new TransactionTemplate(tx);
        transaction.executeWithoutResult(status -> boundary.instance());
        var targets = new PermissionTargetResolver(repo, null, null, null, null);
        @SuppressWarnings("unchecked")
        var targetProvider = (ObjectProvider<PermissionTargetResolver>) mock(ObjectProvider.class);
        when(targetProvider.getObject()).thenReturn(targets);
        permissions = new BusinessActionPermissions(repo, boundary, grants, security, targetProvider, new AgentMessageService(repo, boundary));
        var admission = new ActionAdmissionService(repo, boundary, grants, null, null, null, tx);
        var tasks = new JdbcWorkTaskRepository(jdbc, source, mock(WorkDatabaseDialect.class));
        var dependencies = new JdbcTaskDependencyRepository(jdbc);
        work = spy(new WorkTaskService(tasks, dependencies, new DependencyResolver(tasks, dependencies)));
        attempts = mock(ExecutionAttemptRepository.class);
        var controller = new AgentTaskController(repo, boundary, admission, permissions, work, tasks, attempts);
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
        new AuthorityHttpConfiguration(boundary, security, new AgentTransportSecurity(repo, true)).addInterceptors(routes);
        var connection = new AuthorityController(repo, boundary, grants, admission, null, null, null, null, null);
        mvc = MockMvcBuilders.standaloneSetup(proxy.getProxy(), connection)
                .addInterceptors(routes.authority()).build();

        jdbc.update("INSERT INTO authority_owner VALUES ('owner', 'web:admin'), ('other', 'web:other')");
        for (String agent : new String[]{AGENT, "same-owner", "other-owner"}) {
            jdbc.update("""
                    INSERT INTO authority_identity(worker_id, owner_id, key_hash, generation, enabled_boot, changed_by,
                        changed_ms, read_scope, worker_boot, identity_kind, connection_profile, approval_state)
                    VALUES (?,?,?,1,?,'test',0,'[]',?,'AGENT','LOCAL','APPROVED')
                    """, agent, agent.equals("other-owner") ? "other" : "owner", AuthorityRepository.hash(credential(agent)),
                    boundary.boot(), boot(agent));
        }
    }

    @Test
    void replayAfterLostResponseUsesOneTaskAndOnePermissionAcrossConcurrentRequests() throws Exception {
        String permission = grant(AGENT, 1);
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
        assertThat(permissions.get(permission).usedUses()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT subject_type, subject_id, repository_ref FROM work_task WHERE id=?", taskId))
                .containsEntry("subject_type", "user-task").containsEntry("subject_id", "web:admin").containsEntry("repository_ref", null);

        mvc.perform(submit(AGENT, requestId, "Different text")).andExpect(status().isConflict());
        transaction.executeWithoutResult(status -> permissions.revoke(permission, "web:admin"));
        mvc.perform(submit(AGENT, UUID.randomUUID().toString(), "New task")).andExpect(status().isForbidden());
        assertThat(create(AGENT, requestId, "Summarize the selected notes.").taskId()).isEqualTo(taskId);
        jdbc.update("UPDATE work_task SET state='COMPLETED', version=2 WHERE id=?", taskId);
        when(attempts.findCompletionReport(new TaskId(taskId)))
                .thenReturn(java.util.Optional.of(new CompletionReport(CompletionVerdict.PASS, "Summary ready")));
        mvc.perform(auth(get(PATH+"/"+taskId), AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("COMPLETED")).andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.summary").value("Summary ready"));
        for (String outsider : new String[]{"same-owner", "other-owner"}) {
            mvc.perform(auth(get(PATH+"/"+taskId), outsider)).andExpect(status().isNotFound());
            mvc.perform(auth(get(PATH+"/by-request/"+requestId), outsider)).andExpect(status().isNotFound());
        }
    }

    @Test
    void rejectsUnauthenticatedStaleAndOutOfScopeRequests() throws Exception {
        String requestId = UUID.randomUUID().toString();
        mvc.perform(auth(get("/api/r1/authority/connection-state"), AGENT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.capabilities.ordinaryTasksV1").value(true));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(submit(AGENT, requestId, "No permission")).andExpect(status().isForbidden());
        String permission = grant(AGENT, 2);
        mvc.perform(auth(post(PATH), AGENT).contentType(MediaType.APPLICATION_JSON).content(repo.encode(Map.of(
                "requestId", requestId, "instruction", "Write a report", "workspace", "private"))))
                .andExpect(status().isUnprocessableContent());
        jdbc.update("UPDATE authority_identity SET worker_boot='new-boot' WHERE worker_id=?", AGENT);
        mvc.perform(submit(AGENT, requestId, "Stale boot")).andExpect(status().isUnauthorized());
        jdbc.update("UPDATE authority_identity SET worker_boot=?, enabled_boot=NULL WHERE worker_id=?", boot(AGENT), AGENT);
        mvc.perform(submit(AGENT, requestId, "Disabled Agent")).andExpect(status().isForbidden());
        assertThat(permissions.get(permission).usedUses()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Long.class)).isZero();
    }

    @Test
    void rollsBackPermissionAndTaskIfCreationFailsBeforeReceipt() throws Exception {
        String permission = grant(AGENT, 1);
        String requestId = UUID.randomUUID().toString();
        doAnswer(call -> {
            call.callRealMethod();
            throw new TransientDataAccessResourceException("Forced failure after task insertion");
        }).when(work).create(any());
        mvc.perform(submit(AGENT, requestId, "Try again with the same ID")).andExpect(status().isServiceUnavailable());
        assertThat(permissions.get(permission).usedUses()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Long.class)).isZero();
        mvc.perform(auth(get(PATH+"/by-request/"+requestId), AGENT)).andExpect(status().isNotFound());
        doCallRealMethod().when(work).create(any());
        assertThat(create(AGENT, requestId, "Try again with the same ID").state().name()).isEqualTo("READY");
        assertThat(permissions.get(permission).usedUses()).isEqualTo(1);
    }

    @Test
    void retiredIssuePermissionCannotBeGranted() {
        assertThatThrownBy(() -> transaction.execute(status -> permissions.issue(new ActionPermissionContract.Issue(
                UUID.randomUUID().toString(), "owner", AGENT, ActionScope.Action.ISSUE_WRITE,
                ActionPermissionContract.Scope.ALL, null, 4, System.currentTimeMillis()+60000, null), "web:admin")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Issues are managed in the Personal Secretary");
    }

    private String grant(String agent, int maximumUses) {
        return transaction.execute(status -> permissions.issue(new ActionPermissionContract.Issue(UUID.randomUUID().toString(),
                "owner", agent, ActionScope.Action.TASK_CREATE, ActionPermissionContract.Scope.ALL, null,
                maximumUses, System.currentTimeMillis()+60000, null), "web:admin").id());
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
