package me.asu.aidev.workflow.application;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.domain.CompletionVerdict;
import me.asu.aidev.execution.domain.TaskLease;
import me.asu.aidev.execution.port.ExecutionAttemptRepository;
import me.asu.aidev.work.domain.*;
import me.asu.aidev.work.port.WorkTaskRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowProgressTest {
    final SingleConnectionDataSource data=new SingleConnectionDataSource("jdbc:sqlite::memory:",true);
    final JdbcTemplate jdbc=new JdbcTemplate(data);
    final AuthorityRepository db=new AuthorityRepository(jdbc);
    final AuthorityBoundary boundary=new AuthorityBoundary(db);
    final WorkTaskRepository tasks=mock(WorkTaskRepository.class);
    final ExecutionAttemptRepository attempts=mock(ExecutionAttemptRepository.class);
    final WorkflowPlanService plans=mock(WorkflowPlanService.class);
    final WorkflowRuns.Run run=new WorkflowRuns.Run();
    WorkflowRuns workflows;

    @BeforeEach @SuppressWarnings("unchecked") void setup(){
        jdbc.execute("CREATE TABLE workflow_execution(id TEXT PRIMARY KEY,actor TEXT,definition_id TEXT,run_json TEXT)");
        jdbc.execute("CREATE TABLE web_console_plan_archive(plan_id TEXT,delete_after_epoch_ms INTEGER)");
        ObjectProvider<WorkflowPlanService> provider=mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(plans);
        boundary.human("owner");
        workflows=new WorkflowRuns(db,boundary,null,provider,null,null,tasks,attempts,null);
        run.id="job";run.actor="owner";run.state="RUNNING";run.current="work";run.taskId="job~work~work-1";
        run.spec=new WorkflowRuns.Spec("Brief","Weekly report","work",List.of(
            new WorkflowRuns.Node("work","Work",WorkflowRuns.Kind.TASK,"Write a report","end",null,null,null,List.of()),
            new WorkflowRuns.Node("end","End",WorkflowRuns.Kind.END,"",null,null,null,null,List.of())),List.of());
        run.context="Private context";
    }
    @AfterEach void close(){data.destroy();}

    WorkTask task(String id,TaskState state){
        return new WorkTask(new TaskId(id),TaskType.EXTERNAL_WORK,state,"flexible-plan","job",Set.of("general-work"),
                "general-work","Work",1,null,null,TaskPriority.NORMAL,0,Instant.now(),Instant.now());
    }
    void save(){
        jdbc.update("INSERT OR REPLACE INTO workflow_execution VALUES(?,?,NULL,?)",run.id,run.actor,db.encode(run));
        jdbc.execute("PRAGMA query_only=ON");
    }

    @Test void continuationAndExpiredLeaseAreReadWithoutReconcilingOrChangingTheRun(){
        var original=task(run.taskId,TaskState.CONTINUED);
        var active=task("job~work~work-2",TaskState.RUNNING);
        when(tasks.find(original.id())).thenReturn(Optional.of(original));
        when(plans.effectiveSteps(run.id)).thenReturn(List.of(active));
        var lease=mock(TaskLease.class);
        when(lease.expiresAt()).thenReturn(Instant.EPOCH);
        when(tasks.findLease(active.id())).thenReturn(Optional.of(lease));
        save();
        var progress=workflows.progress(run.id);
        assertThat(progress.taskId()).isEqualTo(active.id().value());
        assertThat(workflows.completedTaskForDelivery(run.id)).isEmpty();
        assertThat(progress.state()).isEqualTo("RUNNING");
        assertThat(progress.taskState()).isEqualTo("INTERRUPTED");
        assertThat(progress.report()).isNull();
        assertThat(db.encode(progress)).doesNotContain("Private context");
        verifyNoInteractions(attempts);
    }

    @Test void failedTaskDoesNotRewriteTheRunOrPresentAnOlderReport(){
        var failed=task(run.taskId,TaskState.FAILED);
        when(tasks.find(failed.id())).thenReturn(Optional.of(failed));
        run.completedTaskId="old";
        save();
        var progress=workflows.progress(run.id);
        assertThat(progress.taskState()).isEqualTo("FAILED");
        assertThat(progress.state()).isEqualTo("RUNNING");
        assertThat(progress.report()).isNull();
        verifyNoInteractions(attempts);
    }

    @Test void finalReportUsesTheCompletedTaskAndPreservesCodePoints(){
        var completed=task(run.taskId,TaskState.COMPLETED);
        when(tasks.find(completed.id())).thenReturn(Optional.of(completed));
        String summary="x".repeat(479)+"🙋"+"Hidden tail";
        when(attempts.findCompletionReport(completed.id())).thenReturn(Optional.of(
            new CompletionReport(CompletionVerdict.REPAIR_REQUIRED,summary)));
        run.state="COMPLETED";run.completedTaskId=run.taskId;run.taskId=null;
        save();
        var progress=workflows.progress(run.id);
        assertThat(progress.goal()).isEqualTo("Weekly report");
        assertThat(workflows.completedTaskForDelivery(run.id)).contains(run.completedTaskId);
        assertThat(progress.shortened()).isTrue();
        assertThat(progress.report()).endsWith("🙋…").doesNotContain("Hidden tail");
        assertThat(progress.verdict()).isEqualTo("REPAIR_REQUIRED");
    }

    @Test void pendingInputDoesNotExposeAReport(){
        run.state="WAITING_USER";run.taskId=null;
        save();
        var progress=workflows.progress(run.id);
        assertThat(progress.state()).isEqualTo("WAITING_USER");
        assertThat(progress.report()).isNull();
        verifyNoInteractions(tasks,attempts);
    }

    @Test void hiddenAndForeignExecutionsAreInaccessible(){
        run.taskId=null;run.state="COMPLETED";run.completedTaskId="private";
        jdbc.update("INSERT INTO web_console_plan_archive VALUES(?,1)",run.id);
        save();
        assertThat(workflows.completedTaskForDelivery(run.id)).isEmpty();
        assertThatThrownBy(()->workflows.progress(run.id)).isInstanceOf(NoSuchElementException.class);
        jdbc.execute("PRAGMA query_only=OFF");
        jdbc.update("DELETE FROM web_console_plan_archive");
        boundary.human("another");
        assertThat(workflows.completedTaskForDelivery(run.id)).isEmpty();
        assertThatThrownBy(()->workflows.progress(run.id)).isInstanceOf(NoSuchElementException.class);
        boundary.human(null);
        assertThatThrownBy(()->workflows.progress(run.id)).isInstanceOf(SecurityException.class);
        verifyNoInteractions(tasks,attempts);
    }
}
