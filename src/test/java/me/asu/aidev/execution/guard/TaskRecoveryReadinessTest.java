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
        assertThat(migration.info().applied()).extracting(info->info.getVersion().getVersion()).contains("1");
        var jdbc=new JdbcTemplate(db);
        assertThat(jdbc.queryForList("SELECT name FROM sqlite_schema WHERE name IN ('goal_business_revision','goal_delivery')")).isEmpty();
        String runId="historic-run";
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('historic-task','EXTERNAL_WORK','COMPLETED','sample@v1',?,1,1,1)
                """,runId);
        jdbc.update("INSERT INTO external_workflow_receipt (workflow_id,event_digest,request_digest,run_id,created_ms,entry_kind) VALUES(?,?,?,?,?,'REQUEST')",
                "sample@v1","source-a:42","historic-digest",runId,1);
        jdbc.update("VACUUM INTO ?",directory.resolve("backup.db").toString());

        Files.copy(directory.resolve("backup.db"),directory.resolve("restored.db"));
        var restored=source("restored.db");
        flyway(restored).validate();
        var reopenedJdbc=new JdbcTemplate(restored);
        assertThat(reopenedJdbc.queryForObject("PRAGMA integrity_check",String.class)).isEqualTo("ok");
        assertThat(reopenedJdbc.queryForList("PRAGMA foreign_key_check")).isEmpty();
        assertThat(reopenedJdbc.queryForObject(
                "SELECT run_id FROM external_workflow_receipt WHERE workflow_id=? AND event_digest=?",String.class,
                "sample@v1","source-a:42")).isEqualTo(runId);
        assertThat(reopenedJdbc.queryForObject("SELECT state FROM work_task WHERE subject_id=?",String.class,runId))
                .isEqualTo("COMPLETED");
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
