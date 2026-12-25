package me.asu.aidev.authority;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.execution.domain.LeaseToken;
import me.asu.aidev.execution.guard.*;
import me.asu.aidev.execution.jdbc.JdbcExecutionAttemptRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.jdbc.JdbcWorkTaskRepository;
import me.asu.aidev.work.jdbc.SqliteWorkDatabaseDialect;
import me.asu.aidev.worker.domain.WorkerId;
import me.asu.aidev.worker.jdbc.JdbcWorkerRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.ui.ExtendedModelMap;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AuthorityPageControllerTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reconnectAndManualStopAreMutuallyExclusive(boolean workspace) {
        var db = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        try {
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(db);
            var jdbc = new JdbcTemplate(db);
            jdbc.update("""
                    INSERT INTO worker(id,runtime_type,max_concurrency,active_leases,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                    VALUES('employee','test',1,1,'ACTIVE',1,1,1)
                    """);
            jdbc.update("""
                    INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,attempt_no,current_worker_id,lease_token,
                            lease_acquired_at_epoch_ms,lease_heartbeat_at_epoch_ms,lease_expires_at_epoch_ms,created_at_epoch_ms,updated_at_epoch_ms)
                    VALUES('task','EXTERNAL_WORK','RUNNING','user-task','web:owner',50,1,'employee','lease',1,1,2,1,1)
                    """);
            jdbc.update("""
                    INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms)
                    VALUES('original','task',1,'employee','lease','RUNNING',1)
                    """);
            var repo = new AuthorityRepository(jdbc);
            var boundary = new AuthorityBoundary(repo);
            boundary.human("web:owner");
            var tasks = new JdbcWorkTaskRepository(jdbc, db, new SqliteWorkDatabaseDialect());
            var id = new TaskId("task");
            var worker = new WorkerId("employee");
            var token = new LeaseToken("lease");
            var workers = new JdbcWorkerRepository(jdbc);
            var attempts = new JdbcExecutionAttemptRepository(jdbc);
            var ledger = new ExecutionLedger(repo);
            var guard = new ExecutionGuard(repo,boundary,ledger,tasks,null,attempts);
            var yields = new ExecutionYieldService(repo,boundary,guard,ledger,tasks,workers,List.of());
            var http = new ExecutionGuardController(repo,guard,yields);
            var execution = new TaskExecutionService(tasks,workers,attempts,null,null,null,List.of(),List.of(),List.of(),null);
            execution.setExecutionGuard(guard,yields);
            assertThat(tasks.findExpiredLeases(Instant.now(),10)).hasSize(1);
            tasks.recordControlEvent("resume-original",id,"original","TASK_RESUME_ENABLED","worker:employee","retain",false,Instant.now());
            if (workspace) {
                var security = mock(WebConsoleSecurityService.class);
                when(security.currentDelegationAuthority("web:owner","A05")).thenReturn("authorized");
                ReflectionTestUtils.setField(guard,"humanSecurity",security);
                jdbc.update("INSERT INTO authority_owner(id,actor) VALUES('owner','web:owner')");
                jdbc.update("""
                        INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,confirmed_by,confirmed_ms)
                        VALUES('task','owner',1,'d','{}',?,'owner',1)
                        """,Long.MAX_VALUE);
                jdbc.update("INSERT INTO execution_context(task_id,plan_id,config_digest,input_json,input_digest) VALUES('task','task','d',?,'d')",
                        repo.encode(new ExecutionGuard.Snapshot(tasks.find(id).orElseThrow(),List.of(),List.of())));
                jdbc.update("""
                        INSERT INTO execution_operation(operation_id,task_id,attempt_id,worker_id,lease_token,plan_id,request_digest,
                            tool_id,repository_ref,resource,state,started_ms)
                        VALUES('op','task','original','employee','lease','task','d','MODEL','workspace','.','STARTED',1)
                        """);
            }
            var model = new ExtendedModelMap();
            new AuthorityPageController(repo,boundary).authorityPage(model);
            assertThat((List<?>)model.get("stopCandidates")).hasSize(1);
            assertThat((List<?>)model.get("unknownOperations")).hasSize(workspace ? 1 : 0);
            assertThat(execution.recoverExpiredLeases(10)).isZero();
            assertThatThrownBy(() -> execution.heartbeat(id,new WorkerId("other"),token)).isInstanceOf(SecurityException.class);
            assertThat(execution.heartbeat(id,worker,token)).isFalse();
            assertThat(tasks.attemptNo(id)).isEqualTo(1);
            assertThat(tasks.findLease(id).orElseThrow().token()).isEqualTo(token);
            String stop = "{\"attemptId\":\"original\",\"allProcessesQuiescent\":true}";
            assertThatThrownBy(() -> http.stopped("task",stop)).isInstanceOf(IllegalStateException.class);
            assertThat(tasks.find(id).orElseThrow().state()).isEqualTo(TaskState.RUNNING);
            jdbc.update("UPDATE work_task SET lease_expires_at_epoch_ms=2");
            if (workspace) {
                assertThat(jdbc.queryForObject("SELECT state FROM execution_operation",String.class)).isEqualTo("STARTED");
                assertThatThrownBy(() -> http.stopped("task",stop)).isInstanceOf(IllegalStateException.class);
                http.reconcile("{\"operationId\":\"op\",\"conclusion\":\"FAILED\"}");
                assertThatThrownBy(() -> execution.heartbeat(id,worker,token)).isInstanceOf(IllegalStateException.class);
            }
            assertThatThrownBy(() -> http.stopped("task","{\"attemptId\":\"original\"}")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new GuardContract.StopEvidence("original","file",null,true)).isInstanceOf(IllegalArgumentException.class);
            http.stopped("task",stop);
            http.stopped("task",stop);
            assertThat(tasks.find(id).orElseThrow().state()).isEqualTo(TaskState.CANCELLED);
            assertThat(workers.find(worker).orElseThrow().activeLeases()).isZero();
            assertThatThrownBy(() -> execution.heartbeat(id,worker,token)).isInstanceOf(RuntimeException.class);
        } finally {
            db.destroy();
        }
    }

    @Test void rendersActivePausedAndRevokedWorkspaceTasksOnSqlite() {
        var db = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        try {
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(db);
            var jdbc = new JdbcTemplate(db);
            jdbc.update("INSERT INTO authority_owner(id,actor) VALUES('owner','web:owner')");
            jdbc.update("""
                    INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,
                                                 confirmed_by,confirmed_ms,paused,revoked)
                    VALUES ('active','owner',1,'d','{}',100,'owner',1,0,0),
                           ('paused','owner',2,'d','{}',100,'owner',2,1,0),
                           ('revoked','owner',3,'d','{}',100,'owner',3,1,1)
                    """);
            var repo = new AuthorityRepository(jdbc);
            var boundary = new AuthorityBoundary(repo);
            boundary.human("web:owner");
            var model = new ExtendedModelMap();
            model.addAllAttributes(Map.of("canOperate",true,"canApprove",true,"consoleAuthEnabled",false,
                    "consoleLocalMode",true,"consolePrincipal","web:owner","csrfToken","test"));
            var template = new AuthorityPageController(repo, boundary).authorityPage(model);
            var resolver = new ClassLoaderTemplateResolver();
            resolver.setPrefix("templates/");
            resolver.setSuffix(".html");
            resolver.setCharacterEncoding("UTF-8");
            var engine = new SpringTemplateEngine();
            engine.setTemplateResolver(resolver);
            var context = new Context();
            context.setVariables(model);
            var html = engine.process(template, context);
            assertThat(html).contains(">active</option>", ">paused · 已暂停</option>", ">revoked · 已撤销</option>")
                    .containsPattern("<option[^>]*disabled=[^>]*>revoked · 已撤销</option>")
                    .doesNotContainPattern("<option[^>]*disabled=[^>]*>(active|paused · 已暂停)</option>");
        } finally {
            db.destroy();
        }
    }
}
