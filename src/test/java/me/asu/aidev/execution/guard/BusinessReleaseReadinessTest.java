package me.asu.aidev.execution.guard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.goal.application.GoalBusiness;
import me.asu.aidev.goal.application.GoalDelivery;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.goal.protocol.http.GoalBusinessController;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.workflow.application.WorkflowRuns;
import me.asu.aidev.workflow.protocol.http.ExternalWorkflowController;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static me.asu.aidev.execution.guard.GuardContract.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** A local release rehearsal. Every data source points to a file owned by this test. */
class BusinessReleaseReadinessTest {
    @TempDir Path directory;

    private DriverManagerDataSource source(String file) {
        return new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve(file)+"?foreign_keys=on&busy_timeout=5000&transaction_mode=IMMEDIATE");
    }

    private static Flyway flyway(DriverManagerDataSource source,String target) {
        return Flyway.configure().dataSource(source).mixed(true).target(target).load();
    }

    @Test void upgradedSnapshotRestoresPrivateOrdersAndTheOriginalExternalReceipt() throws Exception {
        var db=source("live.db");
        flyway(db,"5").migrate();
        var jdbc=new JdbcTemplate(db);
        var goals=new GoalRepository(jdbc);
        var business=new GoalBusiness(goals,mock(WorkflowRuns.class),null,null,null);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db));
        String a=tx.execute(s->order(business,goals,"web:owner-a","Customer A","A-only-reference"));
        String b=tx.execute(s->order(business,goals,"web:owner-b","Customer B","B-only-reference"));
        var aBefore=business.delivery("web:owner-a",a);
        var bBefore=business.delivery("web:owner-b",b);
        jdbc.update("VACUUM INTO ?",directory.resolve("before-v6.db").toString());
        var migration=flyway(db,"6");
        migration.migrate();
        assertThat(migration.info().current().getVersion().getVersion()).isEqualTo("6");
        assertThat(business.delivery("web:owner-a",a)).isEqualTo(aBefore);
        assertThat(business.delivery("web:owner-b",b)).isEqualTo(bBefore);

        var repo=new AuthorityRepository(jdbc);
        var security=new WebConsoleSecurityService("owner-a","synthetic-password");
        var payload=new ExternalWorkflowController.IntakeRequest("general-work","Synthetic order A");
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
        jdbc.update("VACUUM INTO ?",directory.resolve("after-v6.db").toString());

        tx.executeWithoutResult(s->business.recordDelivery("web:owner-a",a,new GoalDelivery.Add(
                aBefore.business().goalRevision(),aBefore.business().latest().revision(),aBefore.entries().size(),
                "EFFORT",null,java.util.Map.of("minutes","13","reference","Written after backup"),null)));
        assertThat(business.delivery("web:owner-a",a)).isNotEqualTo(aBefore);
        Files.copy(directory.resolve("before-v6.db"),directory.resolve("rollback.db"));
        var rollback=source("rollback.db");
        assertThat(flyway(rollback,"5").info().current().getVersion().getVersion()).isEqualTo("5");
        var rollbackBusiness=new GoalBusiness(new GoalRepository(new JdbcTemplate(rollback)),mock(WorkflowRuns.class),null,null,null);
        assertThat(rollbackBusiness.delivery("web:owner-a",a)).isEqualTo(aBefore);

        Files.copy(directory.resolve("after-v6.db"),directory.resolve("restored.db"));
        var restored=source("restored.db");
        flyway(restored,"6").validate();
        var reopenedJdbc=new JdbcTemplate(restored);
        assertThat(reopenedJdbc.queryForObject("PRAGMA integrity_check",String.class)).isEqualTo("ok");
        assertThat(reopenedJdbc.queryForList("PRAGMA foreign_key_check")).isEmpty();
        var reopened=new GoalBusiness(new GoalRepository(reopenedJdbc),mock(WorkflowRuns.class),null,null,null);
        assertThat(reopened.delivery("web:owner-a",a)).isEqualTo(aBefore);
        assertThat(reopened.delivery("web:owner-b",b)).isEqualTo(bBefore);

        var aSession=new MockHttpSession();
        security.login(aSession);
        var bSession=new MockHttpSession();
        // Synthetic owner identity, separate from testing how additional users obtain a session.
        security.login(bSession);
        bSession.setAttribute(WebConsoleSecurityService.SESSION_USERNAME,"owner-b");
        var authority=new AuthorityRepository(reopenedJdbc);
        var http=MockMvcBuilders.standaloneSetup(new GoalBusinessController(reopened,security,authority)).build();
        var path="/api/r1/goals/%s/business/delivery";
        http.perform(get(path.formatted(a)).session(bSession)).andExpect(status().isForbidden());
        http.perform(get(path.formatted(b)).session(aSession)).andExpect(status().isForbidden());
        http.perform(post(path.formatted(a)).session(bSession).contentType("application/json").content("""
                {"goalRevision":0,"expectedRevision":2,"expectedCount":1,"kind":"EFFORT",
                 "fields":{"minutes":"4","reference":"Wrong owner"}}
                """)).andExpect(status().isForbidden());
        var alice=http.perform(get(path.formatted(a)).session(aSession)).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(alice.getContentAsString()).contains("A-only-reference").doesNotContain("B-only-reference");
        var bob=http.perform(get(path.formatted(b)).session(bSession)).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(bob.getContentAsString()).contains("B-only-reference").doesNotContain("A-only-reference");

        var taskService=mock(WorkTaskService.class);
        var external=new ExternalWorkflowController(taskService,null,authority,security,"submit-token","intake-token");
        assertThat(external.request("sample@v1","intake-token","source-a:42",payload).runId()).isEqualTo(runId);
        assertThat(external.status("sample@v1",runId,"submit-token").getBody().state()).isEqualTo("COMPLETED");
        assertThatThrownBy(()->external.request("sample@v1","intake-token","source-a:42",
                new ExternalWorkflowController.IntakeRequest("general-work","Different input")))
                .isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(409));
        verifyNoInteractions(taskService);
    }

    private static String order(GoalBusiness business,GoalRepository goals,String actor,String alias,String reference) {
        var wish=goals.create(actor);
        business.save(actor,wish.id(),new GoalBusiness.Save(0L,wish.revision(),
                new GoalBusiness.Terms(alias,"Synthetic weekly brief",null,"UTC"),new GoalBusiness.FollowUp("",null,"UTC")));
        var agreed=business.decide(actor,wish.id(),new GoalBusiness.Decision(1L,wish.revision(),"CONFIRM",1L,reference));
        business.recordDelivery(actor,wish.id(),new GoalDelivery.Add(wish.revision(),agreed.latest().revision(),0,"DUE",null,
                java.util.Map.of("amount","100","currency","HKD","reference",reference),null));
        return wish.id();
    }

    @Test void enforcedBudgetRetainsUnknownSpendWhileRecordOnlyLeavesAdmissionOpen() {
        var db=source("budget.db");
        flyway(db,"6").migrate();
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
