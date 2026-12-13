package me.asu.aidev.workflow.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.execution.run.NativePlanOwners;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowSchedulesTest {
    @TempDir Path directory;
    JdbcTemplate jdbc;
    WorkflowRuns workflows;
    WorkflowSchedules schedules;
    DataSourceTransactionManager manager;
    String id;
    long originalDue;
    WorkflowSchedules openSchedules() {
        var boundary=mock(AuthorityBoundary.class);when(boundary.human()).thenReturn("admin");
        var owners=mock(NativePlanOwners.class);when(owners.currentOwner()).thenReturn("owner");
        return new WorkflowSchedules(new AuthorityRepository(jdbc),boundary,mock(AuthorityGrantService.class),owners,
                mock(WebConsoleSecurityService.class),workflows,manager);
    }

    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:sqlite:"+directory.resolve("schedules.db"));
        jdbc=new JdbcTemplate(source);manager=new DataSourceTransactionManager(source);
        jdbc.execute("CREATE TABLE authority_owner(id TEXT PRIMARY KEY,actor TEXT)");
        jdbc.update("INSERT INTO authority_owner VALUES('owner','admin')");
        jdbc.execute("CREATE TABLE workflow_execution(id TEXT,state TEXT)");
        jdbc.execute("CREATE TABLE work_task(subject_id TEXT,lease_token TEXT)");
        try(var stream=getClass().getResourceAsStream("/db/migration/V1__initial_schema.sql")) {
            String schema=new String(Objects.requireNonNull(stream).readAllBytes(),StandardCharsets.UTF_8);
            int start=schema.indexOf("CREATE TABLE workflow_schedule (");
            jdbc.execute(schema.substring(start,schema.indexOf(';',start)));
        }
        workflows=mock(WorkflowRuns.class);
        schedules=openSchedules();
        var spec=new WorkflowRuns.Spec("Task","Return text","task",List.of(
            new WorkflowRuns.Node("task","Task",WorkflowRuns.Kind.TASK,"Return text","end",Map.of(),null,WorkflowRuns.Assignment.GENERAL,List.of()),
            new WorkflowRuns.Node("end","End",WorkflowRuns.Kind.END,"",null,Map.of(),null,null,List.of())),List.of());
        id=UUID.randomUUID().toString();originalDue=System.currentTimeMillis()+120000;
        schedules.save(new WorkflowSchedules.Save(id,spec,"DAILY","Asia/Tokyo",originalDue),null);
        verify(workflows).validateProfileReferences(spec);
        clearInvocations(workflows);
    }
    @Test void weeklyBriefCannotScheduleReplaysWithoutFreshEvidence() {
        var method=me.asu.aidev.goal.application.GoalMethod.from(Map.of("name","Brief","purpose","Compile the brief",
                "inputs","Source","steps","Read it","output","Brief","checks","Verify","exceptions","Stop")).workflow();
        var brief=new WorkflowRuns.Spec(method.title(),method.goal(),method.entry(),method.nodes(),List.of(),List.of(),
                false,false,List.of(),Map.of(),true);
        var request=new WorkflowSchedules.Save(UUID.randomUUID().toString(),brief,"WEEKLY","Asia/Tokyo",originalDue);
        assertThatThrownBy(()->schedules.save(request,null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("manual start");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_schedule",Integer.class)).isEqualTo(1);
        verifyNoInteractions(workflows);
    }
    @Test void missedOccurrenceWaitsForDecisionWithoutStartingWork() {
        jdbc.update("UPDATE workflow_schedule SET next_ms=? WHERE id=?",System.currentTimeMillis()-120000,id);
        schedules.tick();
        assertThat(jdbc.queryForObject("SELECT state FROM workflow_schedule",String.class)).isEqualTo("NEEDS_CONFIRMATION");
        verifyNoInteractions(workflows);
    }

    @Test void missedTimeAndLostRunNowResponseNeverTriggerASecondExecution() {
        jdbc.update("UPDATE workflow_schedule SET next_ms=? WHERE id=?",System.currentTimeMillis()-120000,id);
        schedules.tick();
        var restarted=openSchedules();
        restarted.tick();
        verifyNoInteractions(workflows);
        var run=new WorkflowRuns.Run();run.id="manual-one";
        when(workflows.startScheduled(eq(id),anyLong())).thenAnswer(call->{
            jdbc.update("INSERT INTO workflow_execution VALUES(?,'RUNNING')",run.id);
            return run;
        });
        var tx=new TransactionTemplate(manager);
        var decision=new WorkflowSchedules.Control(1,"run-now",null);
        tx.executeWithoutResult(status->restarted.control(id,decision,null));
        var reconnected=openSchedules();
        assertThatThrownBy(()->tx.executeWithoutResult(status->reconnected.control(id,decision,null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Schedule changed");
        reconnected.tick();
        var saved=jdbc.queryForMap("SELECT last_execution, next_ms, state FROM workflow_schedule");
        assertThat(saved).containsEntry("last_execution",run.id).containsEntry("state","ACTIVE");
        assertThat(((Number)saved.get("next_ms")).longValue()).isGreaterThan(System.currentTimeMillis());
        verify(workflows).startScheduled(eq(id),anyLong());
    }

    @Test void failedStartLeavesNeitherAPartialRunNorAConsumedDecision() {
        when(workflows.startScheduled(eq(id),anyLong())).thenAnswer(call->{
            jdbc.update("INSERT INTO workflow_execution VALUES('partial','RUNNING')");
            throw new IllegalStateException("Simulated dispatch failure");
        });
        var decision=new WorkflowSchedules.Control(0,"run-now",null);
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(status->schedules.control(id,decision,null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Simulated dispatch failure");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_execution",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT version FROM workflow_schedule",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT next_ms FROM workflow_schedule",Long.class)).isEqualTo(originalDue);
    }
    @Test void stoppedArrangementDoesNotStopOrStartTheCurrentExecution() {
        jdbc.update("INSERT INTO workflow_execution VALUES('old','RUNNING')");
        jdbc.update("UPDATE workflow_schedule SET last_execution='old' WHERE id=?",id);
        schedules.control(id,new WorkflowSchedules.Control(0,"stop",null),null);
        assertThat(jdbc.queryForObject("SELECT state FROM workflow_schedule",String.class)).isEqualTo("STOPPED");
        assertThat(jdbc.queryForObject("SELECT state FROM workflow_execution",String.class)).isEqualTo("RUNNING");
        verifyNoInteractions(workflows);
    }
    @Test void manualRunCannotReplayAnInterruptedExecutionWithRetainedLease() {
        jdbc.update("INSERT INTO workflow_execution VALUES('old','FAILED')");
        jdbc.update("INSERT INTO work_task VALUES('old','retained-lease')");
        jdbc.update("UPDATE workflow_schedule SET last_execution='old' WHERE id=?",id);
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(status->schedules.control(id,new WorkflowSchedules.Control(0,"run-now",null),null))).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT next_ms FROM workflow_schedule",Long.class)).isEqualTo(originalDue);
        verify(workflows).validateProfileReferences(any());
        verifyNoMoreInteractions(workflows);
    }
    @Test void calendarTimesUseTheSavedZoneAndDoNotRepeatDuringDstOverlap() {
        assertThat(WorkflowSchedules.next("DAILY","Asia/Tokyo","09:00",1,Instant.parse("2026-11-14T00:30:00Z").toEpochMilli())).isEqualTo(Instant.parse("2026-11-15T00:00:00Z").toEpochMilli());
        assertThat(WorkflowSchedules.next("WEEKLY","Asia/Tokyo","09:00",1,Instant.parse("2026-11-14T00:30:00Z").toEpochMilli())).isEqualTo(Instant.parse("2026-11-16T00:00:00Z").toEpochMilli());
        assertThat(WorkflowSchedules.next("DAILY","America/New_York","02:30",1,Instant.parse("2026-03-07T08:00:00Z").toEpochMilli())).isEqualTo(Instant.parse("2026-03-08T07:30:00Z").toEpochMilli());
        assertThat(WorkflowSchedules.next("DAILY","America/New_York","01:30",1,Instant.parse("2026-11-01T05:45:00Z").toEpochMilli())).isEqualTo(Instant.parse("2026-11-02T06:30:00Z").toEpochMilli());
    }
}
