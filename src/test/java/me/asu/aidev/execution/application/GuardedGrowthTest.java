package me.asu.aidev.execution.application;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.domain.CompletionVerdict;
import me.asu.aidev.execution.guard.ExecutionGuard;
import me.asu.aidev.worker.application.TeamMembers;
import me.asu.aidev.work.application.DependencyResolver;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.domain.WorkTask;
import me.asu.aidev.work.port.WorkTaskRepository;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;

class GuardedGrowthTest {
    @Test void onlyTheLatestSettledAttemptDispatchesCompletion() {
        var guard=mock(ExecutionGuard.class);
        var tasks=mock(WorkTaskRepository.class);
        var members=mock(TeamMembers.class);
        var dispatcher=mock(TaskCompletionDispatcher.class);
        var dependencyResolver=mock(DependencyResolver.class);
        var execution=new TaskExecutionService(tasks,null,null,dependencyResolver,dispatcher,members,
                List.of(),List.of(),List.of(),null);
        execution.setExecutionGuard(guard,null);

        var id=new TaskId("task");
        var task=mock(WorkTask.class);
        var report=new CompletionReport(CompletionVerdict.PASS,"Done","Reusable result");
        when(tasks.find(id)).thenReturn(Optional.of(task));
        when(task.state()).thenReturn(TaskState.COMPLETED);
        when(guard.completions("plan")).thenReturn(List.of(Map.of(
                "task_id","task","attempt_id","attempt","event_type","COMPLETED","report_json","receipt")));
        when(guard.decode("receipt",CompletionReport.class)).thenReturn(report);

        execution.drainGuardedCompletions("plan");
        verify(guard).completionApplied("attempt");
        verifyNoInteractions(members,dispatcher);

        when(guard.latestAttempt("task","attempt")).thenReturn(true);
        execution.drainGuardedCompletions("plan");
        var order=inOrder(dispatcher,dependencyResolver);
        order.verify(dispatcher).dispatch(any());
        order.verify(dependencyResolver).refreshDependents(id);
    }
}
