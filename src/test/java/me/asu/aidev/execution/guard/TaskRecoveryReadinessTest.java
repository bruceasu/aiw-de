package me.asu.aidev.execution.guard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Base64;
import java.util.Map;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.execution.config.ExecutionWorkbench;
import me.asu.aidev.execution.config.WorkbenchContract;
import me.asu.aidev.execution.skills.SkillFileContract;
import me.asu.aidev.work.application.ImageAttachments;
import me.asu.aidev.authority.AuthorityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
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

    @Test void v1SnapshotRestoresTheOrdinaryTaskDelivery() throws Exception {
        var db=source("live.db");
        var migration=flyway(db);
        migration.migrate();
        assertThat(migration.info().applied()).extracting(info->info.getVersion().getVersion()).contains("1");
        var jdbc=new JdbcTemplate(db);
        assertThat(jdbc.queryForList("SELECT name FROM sqlite_schema WHERE name IN ('goal_business_revision','goal_delivery')")).isEmpty();
        String runId="historic-run";
        jdbc.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('historic-task','EXTERNAL_WORK','COMPLETED','user-task',?,1,1,1)
                """,runId);
        jdbc.update("VACUUM INTO ?",directory.resolve("backup.db").toString());

        Files.copy(directory.resolve("backup.db"),directory.resolve("restored.db"));
        var restored=source("restored.db");
        flyway(restored).validate();
        var reopenedJdbc=new JdbcTemplate(restored);
        assertThat(reopenedJdbc.queryForObject("PRAGMA integrity_check",String.class)).isEqualTo("ok");
        assertThat(reopenedJdbc.queryForList("PRAGMA foreign_key_check")).isEmpty();
        assertThat(reopenedJdbc.queryForObject("SELECT state FROM work_task WHERE subject_id=?",String.class,runId))
                .isEqualTo("COMPLETED");
    }

    private static void createRunningAttempts(JdbcTemplate jdbc) {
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
    }

    @Test void pricesStayInMemoryAndRestartLeavesUnverifiableCostsPending() {
        var db=source("usage.db");
        flyway(db).migrate();
        var jdbc=new JdbcTemplate(db);
        var repo=new AuthorityRepository(jdbc);
        var boundary=new AuthorityBoundary(repo);
        boundary.human("web:owner-a");
        var ledger=new ExecutionLedger(repo);
        var guard=new ExecutionGuard(repo,boundary,ledger,null,null,null);
        jdbc.update("INSERT INTO authority_owner VALUES('owner','web:owner-a')");
        createRunningAttempts(jdbc);
        var price=new Price("USD",1_000_000,0,0);
        var policy=new Policy(PROTOCOL,"owner","plan",1,Long.MAX_VALUE,List.of(),List.of(),1,List.of());
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db));
        tx.executeWithoutResult(s->guard.confirm(policy,price));
        jdbc.update("INSERT INTO execution_context(task_id,plan_id,config_digest,input_json,input_digest) VALUES('task','plan','config','input','digest')");
        assertThat(jdbc.queryForObject("SELECT policy_json FROM execution_policy",String.class)).doesNotContain("1000000","inputPerMillion","USD");
        assertThat(guard.matchesOriginalPrice("task",price)).isTrue();
        assertThat(guard.matchesOriginalPrice("task",new Price("USD",2_000_000,0,0))).isFalse();

        tx.executeWithoutResult(s->{
            ledger.claimed("task","first","plan");
            ledger.claimed("task","first","plan");
            ledger.start("task","first");
            ledger.usage("first",new Usage(30,0,0),false);
            ledger.settle("first",System.currentTimeMillis());
            ledger.claimed("task","second","plan");
            ledger.start("task","second");
            ledger.usage("second",new Usage(60,0,0),false);
        });
        var restarted=new ExecutionLedger(repo);
        tx.executeWithoutResult(s->restarted.settle("second",System.currentTimeMillis()));
        assertThat(jdbc.queryForObject("SELECT cost_micros FROM execution_meter WHERE attempt_id='first'",Long.class)).isEqualTo(30L);
        assertThat(jdbc.queryForObject("SELECT cost_micros FROM execution_meter WHERE attempt_id='second'",Long.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT input_tokens FROM execution_meter WHERE attempt_id='second'",Long.class)).isEqualTo(60L);
        assertThat(jdbc.queryForObject("SELECT price_unit FROM execution_policy WHERE plan_id='plan'",String.class)).isEqualTo("USD");
    }

    @Test void workbenchStoresImagesWithTheirMessageAndReplaysTheSameBatch() {
        var db=source("workbench.db");
        flyway(db).migrate();
        var jdbc=new JdbcTemplate(db);
        var repo=new AuthorityRepository(jdbc);
        var boundary=new AuthorityBoundary(repo);
        boundary.human("web:owner-a");
        var guard=mock(ExecutionGuard.class);
        var workbench=new ExecutionWorkbench(repo,boundary,guard);
        jdbc.update("INSERT INTO authority_owner VALUES('owner','web:owner-a'),('other','web:owner-b')");
        createRunningAttempts(jdbc);
        long now=System.currentTimeMillis();
        jdbc.update("""
                UPDATE work_task SET lease_token='lease-1',current_worker_id='worker',
                    lease_acquired_at_epoch_ms=?,lease_expires_at_epoch_ms=?,lease_heartbeat_at_epoch_ms=?
                 WHERE id='task'
                """,now,now+60_000,now);
        jdbc.update("""
                INSERT INTO execution_policy(plan_id,owner_id,revision,digest,policy_json,expires_ms,confirmed_by,confirmed_ms)
                VALUES('plan','owner',1,'digest','{}',1000,'test',1)
                """);
        jdbc.update("INSERT INTO execution_context(task_id,plan_id,config_digest,input_json,input_digest) VALUES('task','plan','config','input','digest')");
        var context=new ExecutionGuard.Snapshot(new ExecutionGuard.TaskBasis(null,null,"",1,null,null,java.util.Set.of(),null,null,null),
                List.of(),List.of());
        when(guard.context("task")).thenReturn(new ExecutionGuard.Context(PROTOCOL,"plane","task","plan","owner",1,
                "config","digest",context,null,null));
        var lease=new Lease("worker","first","lease-1");
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db));
        tx.execute(s->workbench.machine("task",new WorkbenchContract.MachineCommand(lease,"OPEN",null,"IMAGES",null,null)));

        byte[] bytes=Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==");
        var image=new ImageAttachments.Image("diagram","image/gif",SkillFileContract.hash(bytes),Base64.getEncoder().encodeToString(bytes));
        var send=new WorkbenchContract.HumanCommand("request-1","SEND","task","first",1,"STEER","Look at this.",null,List.of(image));
        var first=tx.execute(s->workbench.command(send));
        var repeated=tx.execute(s->workbench.command(send));
        assertThat(repeated).isEqualTo(first);
        assertThat(workbench.receipt(new WorkbenchContract.ReceiptQuery("request-1"))).isEqualTo(Map.of("found",true,"result",first));
        String messageId=(String)((Map<?,?>)first).get("id");
        assertThat(workbench.images(new WorkbenchContract.ImageQuery("task",messageId))).containsExactly(image);
        boundary.human("web:owner-b");
        assertThat(workbench.images(new WorkbenchContract.ImageQuery("task",messageId))).isEmpty();
        boundary.human("web:owner-a");

        var reserve=new WorkbenchContract.MachineCommand(lease,"RESERVE","batch-1","STEER",null,null);
        var batch=tx.execute(s->workbench.machine("task",reserve));
        assertThat(batch.messages().getFirst().images()).containsExactly(image);
        var replay=tx.execute(s->workbench.machine("task",reserve));
        assertThat(replay).isEqualTo(batch);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_workbench_batch",Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_workbench_message",Integer.class)).isOne();
    }
}
