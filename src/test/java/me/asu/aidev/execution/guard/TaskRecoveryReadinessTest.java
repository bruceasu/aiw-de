package me.asu.aidev.execution.guard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.workflow.protocol.http.ExternalWorkflowController;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static me.asu.aidev.execution.guard.GuardContract.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** A local release rehearsal. Every data source points to a file owned by this test. */
class TaskRecoveryReadinessTest {
    @TempDir Path directory;

    private DriverManagerDataSource source(String file) {
        return new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve(file)+"?foreign_keys=on&busy_timeout=5000&transaction_mode=IMMEDIATE");
    }

    private static Flyway flyway(DriverManagerDataSource source) {
        return Flyway.configure().dataSource(source).mixed(true).load();
    }

    @Test void v1SnapshotRestoresTheOriginalExternalReceipt() throws Exception {
        var db=source("live.db");
        var migration=flyway(db);
        migration.migrate();
        assertThat(migration.info().applied()).extracting(info->info.getVersion().getVersion()).containsExactly("1");
        var jdbc=new JdbcTemplate(db);
        assertThat(jdbc.queryForList("SELECT name FROM sqlite_schema WHERE name IN ('goal_business_revision','goal_delivery')")).isEmpty();
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db));
        var repo=new AuthorityRepository(jdbc);
        var security=new WebConsoleSecurityService("owner-a","synthetic-password");
        var payload=new ExternalWorkflowController.IntakeRequest("general-work","Synthetic task A");
        var createTask=mock(WorkTaskService.class);
        when(createTask.create(any(CreateWorkTaskCommand.class))).thenAnswer(call->{
            CreateWorkTaskCommand command=call.getArgument(0);
            jdbc.update("""
                    INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                    VALUES(?,'EXTERNAL_WORK','COMPLETED','sample@v1',?,1,1,1)
                    """,command.id().value(),command.subjectId());
            return null;
        });
        var intake=new ExternalWorkflowController(createTask,null,repo,security,"submit-token","intake-token");
        var start=new CountDownLatch(1);
        Callable<String> send=()->{
            start.await();
            return tx.execute(s->intake.request("sample@v1","intake-token","source-a:42",payload).runId());
        };
        String runId;
        try(var callers=Executors.newFixedThreadPool(2)) {
            var first=callers.submit(send);
            var second=callers.submit(send);
            start.countDown();
            runId=first.get(10,TimeUnit.SECONDS);
            assertThat(second.get(10,TimeUnit.SECONDS)).isEqualTo(runId);
        }
        verify(createTask,times(1)).create(any(CreateWorkTaskCommand.class));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM external_workflow_receipt",Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task",Integer.class)).isOne();
        jdbc.update("VACUUM INTO ?",directory.resolve("backup.db").toString());

        Files.copy(directory.resolve("backup.db"),directory.resolve("restored.db"));
        var restored=source("restored.db");
        flyway(restored).validate();
        var reopenedJdbc=new JdbcTemplate(restored);
        assertThat(reopenedJdbc.queryForObject("PRAGMA integrity_check",String.class)).isEqualTo("ok");
        assertThat(reopenedJdbc.queryForList("PRAGMA foreign_key_check")).isEmpty();
        var taskService=mock(WorkTaskService.class);
        var external=new ExternalWorkflowController(taskService,null,new AuthorityRepository(reopenedJdbc),security,"submit-token","intake-token");
        assertThat(external.request("sample@v1","intake-token","source-a:42",payload).runId()).isEqualTo(runId);
        assertThat(external.status("sample@v1",runId,"submit-token").getBody().state()).isEqualTo("COMPLETED");
        assertThatThrownBy(()->external.request("sample@v1","intake-token","source-a:42",
                new ExternalWorkflowController.IntakeRequest("general-work","Different input")))
                .isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(409));
        verifyNoInteractions(taskService);
    }

    @Test void enforcedBudgetRetainsUnknownSpendWhileRecordOnlyLeavesAdmissionOpen() {
        var db=source("budget.db");
        flyway(db).migrate();
        var jdbc=new JdbcTemplate(db);
        var repo=new AuthorityRepository(jdbc);
        var ledger=new ExecutionLedger(repo,null,new ExecutionAccounting("enforce"));
        var observer=new ExecutionLedger(repo,null,new ExecutionAccounting("record-only"));
        var price=new Price("USD","synthetic",1_000_000,0,0);
        var budget=new Budget(100_000L,10L,100L,1_000,60,price);
        var policy=new Policy(PROTOCOL,"owner","plan",1,1000,List.of(),List.of(),budget);
        jdbc.update("INSERT INTO authority_owner VALUES('owner','web:owner-a')");
        jdbc.update("""
                INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,confirmed_by,confirmed_ms)
                VALUES('plan','owner',1,'digest',?,1000,'test',1)
                """,repo.encode(policy));
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('task','EXTERNAL_WORK','RUNNING','flexible-plan','plan',1,1,1)
                """);
        jdbc.update("""
                INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                VALUES('worker','local',1,'ACTIVE',1,1,1)
                """);
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms)
                VALUES('first','task',1,'worker','lease-1','RUNNING',1),
                      ('second','task',2,'worker','lease-2','RUNNING',1)
                """);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db));
        tx.executeWithoutResult(s->ledger.configure(policy));
        assertThat(ledger.admits(policy)).isTrue();
        tx.executeWithoutResult(s->{
            ledger.reserve("task","first",policy);
            ledger.reserve("task","first",policy);
        });
        assertThat(ledger.admits(policy)).isFalse();
        assertThat(observer.admits(policy)).isTrue();
        assertThatThrownBy(()->tx.executeWithoutResult(s->ledger.reserve("task","second",policy)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("BUDGET");
        tx.executeWithoutResult(s->{
            ledger.start("task","first");
            ledger.usage("first",new Usage(30,0,0),false);
            ledger.settle("first",System.currentTimeMillis());
        });
        assertThat(ledger.admits(policy)).isTrue();
        tx.executeWithoutResult(s->{
            ledger.reserve("task","second",policy);
            ledger.start("task","second");
            ledger.usage("second",null,true);
            ledger.settle("second",System.currentTimeMillis());
            ledger.settle("second",System.currentTimeMillis());
        });
        var balance=jdbc.queryForMap("SELECT used_value,reserved_value,unknown_count FROM execution_budget WHERE dimension='COST_MICROS'");
        assertThat(((Number)balance.get("used_value")).longValue()).isEqualTo(30);
        assertThat(((Number)balance.get("reserved_value")).longValue()).isEqualTo(60);
        assertThat(((Number)balance.get("unknown_count")).longValue()).isOne();
        assertThat(ledger.available("plan",Dimension.COST_MICROS,"",1)).isFalse();
        assertThat(observer.available("plan",Dimension.COST_MICROS,"",1)).isTrue();
        assertThat(jdbc.queryForObject("SELECT cost_micros FROM execution_meter WHERE attempt_id='second'",Long.class)).isNull();
    }
}
