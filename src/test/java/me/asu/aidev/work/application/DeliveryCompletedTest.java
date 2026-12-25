package me.asu.aidev.work.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.application.ExecutionLocations;
import me.asu.aidev.execution.application.TaskCompletionContext;
import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.execution.domain.LeaseToken;
import me.asu.aidev.execution.jdbc.JdbcExecutionAttemptRepository;
import me.asu.aidev.execution.config.ManagerProfileSelection;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.domain.CompletionVerdict;
import me.asu.aidev.execution.guard.ExecutionGuard;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.jdbc.*;
import me.asu.aidev.worker.application.TeamMembers;
import me.asu.aidev.worker.domain.WorkerId;
import me.asu.aidev.worker.jdbc.JdbcWorkerRepository;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

class DeliveryCompletedTest {
    private static final String OWNER = "web:operator";
    private final SingleConnectionDataSource db = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private final TeamMembers members = mock(TeamMembers.class);
    private final ManagerProfileSelection manager = mock(ManagerProfileSelection.class);
    private final MockHttpSession session = new MockHttpSession();
    private TaskController controller;
    private JdbcWorkTaskRepository tasks;
    private TaskExecutionService execution;

    @BeforeEach void setUp() {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_schema.sql")).execute(db);
        jdbc.update("""
                INSERT INTO worker(id,runtime_type,max_concurrency,status,registered_at_epoch_ms,last_heartbeat_at_epoch_ms,updated_at_epoch_ms)
                VALUES('worker','test',1,'ACTIVE',1,1,1)
                """);
        var security = mock(WebConsoleSecurityService.class);
        when(security.actor(session)).thenReturn(OWNER);
        var repository = new AuthorityRepository(jdbc);
        tasks = new JdbcWorkTaskRepository(jdbc, db, new SqliteWorkDatabaseDialect());
        var deps = new JdbcTaskDependencyRepository(jdbc);
        var work = new WorkTaskService(tasks, deps, new DependencyResolver(tasks, deps));
        execution = new TaskExecutionService(tasks, new JdbcWorkerRepository(jdbc), new JdbcExecutionAttemptRepository(jdbc),
                null, null, members, List.of(), List.of(), List.of(), null);
        controller = new TaskController(security, work, tasks, deps, execution, jdbc, new AuthorityBoundary(repository),
                members, mock(TaskWorkspace.class), mock(ExecutionGuard.class), manager,
                new TransactionTemplate(new DataSourceTransactionManager(db)), mock(ExecutionLocations.class), null, repository);
    }

    @AfterEach void close() {
        if (controller != null) controller.stopReviews();
        db.destroy();
    }

    private DeliveryCompleted.Delivery complete(String id, int number, String summary) {
        jdbc.update("UPDATE work_task SET state='COMPLETED',attempt_no=?,version=version+1 WHERE id=?", number, id);
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms,
                    completion_verdict,completion_summary) VALUES(?,?,?,'worker',?,'COMPLETED',1,'PASS',?)
                """, UUID.randomUUID().toString(), id, number, UUID.randomUUID().toString(), summary);
        var task = controller.detail(id, session).task();
        var events = new java.util.ArrayList<Object>();
        new DeliveryCompleted(events::add).onCompleted(new TaskCompletionContext(task, null,
                new CompletionReport(CompletionVerdict.PASS, summary)));
        assertThat(events).hasSize(1);
        return (DeliveryCompleted.Delivery) events.getFirst();
    }

    private TaskController.ConsolePage page(int number, int size, String state, String q) {
        return controller.consolePage(null, number, size, state, q, session);
    }

    @Test void pageUsesStableOrderAndAppliesOwnerScopeAndLiteralSearchBeforeCounting() throws Exception {
        for (int i = 0; i < 105; i++) {
            jdbc.update("""
                    INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms,instruction)
                    VALUES(?,'EXTERNAL_WORK',?,'user-task',?,50,1,1,?)
                    """, "row-%03d".formatted(i), i % 2 == 0 ? "READY" : "CANCELLED", i == 104 ? "other" : OWNER,
                    i % 3 == 0 ? "Review 品質 50%_!" : "Other");
        }
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(get("/api/tasks").session(session).param("view","console").param("page","2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pageSize").value(40))
                .andExpect(jsonPath("$.total").value(104)).andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.tasks.length()").value(40)).andExpect(jsonPath("$.tasks[0].id.value").value("row-040"));
        for (int size : List.of(20, 40, 80, 100)) {
            assertThat(page(1, size, "", "").tasks()).hasSize(size);
            var last = page(999, size, "", "");
            assertThat(last.page()).isEqualTo(last.totalPages());
            assertThat(last.tasks()).hasSize(104 % size);
            assertThat(last.tasks().getLast().id().value()).isEqualTo("row-103");
        }
        assertThat(page(1, 20, "READY", "review 品質 50%_!").total()).isEqualTo(18);
        assertThat(page(1, 20, "", "ROW-099").total()).isOne();
        assertThat(page(1, 20, "", "%").total()).isEqualTo(35);
        assertThat(page(1, 20, "", "_").total()).isEqualTo(35);
        assertThat(page(2, 20, "FAILED", "").page()).isOne();
        assertThat(controller.consolePage("other-execution", 1, 40, "", "", session).tasks()).isEmpty();
        assertThatThrownBy(() -> page(0, 40, "", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> page(1, 500, "", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> page(1, 40, "INVALID", "")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void queuedPauseBlocksClaimAndCancelledTaskProvidesCopyText() {
        var task = controller.create(new TaskController.Create(null, "Build", "Show results", Set.of()), session);
        String id = task.id().value();
        var paused = controller.pauseOrResume(id, "pause", new TaskController.Change(task.version(), "hold"), session);
        assertThat(paused.progress().phase()).isEqualTo("PAUSED");
        assertThat(page(1, 20, "PAUSED", "").total()).isOne();
        assertThat(page(1, 20, "READY", "").total()).isZero();
        assertThat(tasks.findReadySchedulingCandidates()).isEmpty();
        assertThat(tasks.findReadyCandidates()).isEmpty();
        var now = Instant.now();
        assertThat(tasks.claim(task.id(), new WorkerId("worker"), new LeaseToken("lease"), now, now.plusSeconds(60), now)).isEmpty();
        var resumed = controller.pauseOrResume(id, "resume", new TaskController.Change(paused.task().version(), "go"), session);
        assertThat(resumed.progress()).isNull();
        assertThat(tasks.findReadyCandidates()).hasSize(1);
        var cancelled = controller.cancel(id, new TaskController.Change(resumed.task().version(), "stop"), session);
        assertThat(cancelled.editableInstruction()).isEqualTo("Build\n\nAcceptance criteria:\nShow results");
        var copy = controller.create(new TaskController.Create(null, cancelled.editableInstruction(), null, Set.of()), session);
        assertThat(copy.id()).isNotEqualTo(task.id());
        assertThat(controller.detail(id,session).task().state()).isEqualTo(TaskState.CANCELLED);
    }

    @Test void onlyCurrentPauseCanBeAcknowledgedAndStopWins() {
        var task = controller.create(new TaskController.Create(null, "Build", null, Set.of()), session);
        String id = task.id().value();
        var worker = new WorkerId("worker");
        var token = new LeaseToken("lease");
        jdbc.update("""
                UPDATE work_task SET state='RUNNING',attempt_no=1,current_worker_id='worker',lease_token='lease',
                    lease_acquired_at_epoch_ms=1,lease_heartbeat_at_epoch_ms=1,lease_expires_at_epoch_ms=? WHERE id=?
                """, System.currentTimeMillis()+60000, id);
        jdbc.update("""
                INSERT INTO execution_attempt(id,task_id,attempt_no,worker_id,lease_token,state,created_at_epoch_ms)
                VALUES('a',?,1,'worker','lease','RUNNING',1)
                """, id);
        var hold = new TaskController.Change(task.version(), "hold");
        assertThatThrownBy(() -> controller.pauseOrResume(id, "pause", hold, session)).isInstanceOf(IllegalStateException.class);
        tasks.recordControlEvent("pausable-a",task.id(),"a","TASK_PAUSE_SUPPORTED","worker:worker","supported",false,Instant.now());
        assertThat(controller.pauseOrResume(id,"pause",hold,session).progress().phase()).isEqualTo("PAUSING");
        assertThat(page(1, 20, "PAUSING", "").total()).isOne();
        assertThat(page(1, 20, "RUNNING", "").total()).isZero();
        String request = execution.workerHeartbeat(task.id(),worker,token,null,null).pauseId();
        assertThat(request).isNotBlank();
        execution.workerHeartbeat(task.id(),worker,token,null,request);
        var paused = controller.detail(id,session);
        assertThat(paused.progress().phase()).isEqualTo("PAUSED");
        assertThat(page(1, 40, "PAUSED", "").total()).isOne();
        assertThat(page(1, 40, "PAUSING", "").total()).isZero();
        controller.pauseOrResume(id,"resume",new TaskController.Change(paused.task().version(),"go"),session);
        assertThat(execution.workerHeartbeat(task.id(),worker,token,null,request).pauseId()).isNull();
        var resumed = controller.detail(id,session);
        assertThat(resumed.progress().attemptId()).isEqualTo("a");
        controller.pauseOrResume(id,"pause",new TaskController.Change(resumed.task().version(),"wait"),session);
        assertThat(execution.workerHeartbeat(task.id(),worker,token,null,request).pauseId()).isNotNull().isNotEqualTo(request);
        var pending = controller.detail(id,session);
        assertThat(pending.progress().phase()).isEqualTo("PAUSING");
        controller.cancel(id,new TaskController.Change(pending.task().version(),"stop"),session);
        var stop = execution.workerHeartbeat(task.id(),worker,token,null,null);
        assertThat(stop.stopRequested()).isTrue();
        assertThat(stop.pauseId()).isNull();
        jdbc.update("UPDATE work_task SET lease_expires_at_epoch_ms=2 WHERE id=?", id);
        assertThat(page(1, 20, "INTERRUPTED", "").total()).isOne();
        assertThat(page(1, 20, "RUNNING", "").total()).isZero();
    }

    @Test void insufficientProofAllowsAnotherAttemptWithNewInstructionsAndKeepsReasonPrivate() {
        var task = controller.create(new TaskController.Create(null, "Build", "Show results", Set.of()), session);
        var event = complete(task.id().value(), 4, "Built");
        when(manager.acceptTask(eq(OWNER), eq(task.id().value()), anyMap())).thenReturn(
                new ManagerProfileSelection.Assessment("one", "INSUFFICIENT_EVIDENCE", "Show the log", null));
        controller.processDelivery(event);
        controller.processDelivery(event);
        verify(manager).acceptTask(eq(OWNER), eq(task.id().value()), argThat(data -> data.get("workerReport").equals("Built")));
        var detail = controller.detail(task.id().value(), session);
        assertThat(detail.managerAcceptance().needsFollowUp()).isTrue();
        assertThat(controller.consoleTasks(null, session).reworkTaskIds()).containsExactly(task.id().value());
        var retry = controller.retry(task.id().value(), new TaskController.Retry(event.version(), "private",
                detail.editableInstruction() + "\nShow the log"), session);
        assertThat(retry.task().state()).isEqualTo(TaskState.READY);
        assertThat(controller.consoleTasks(null, session).reworkTaskIds()).isEmpty();
        assertThat(retry.task().instruction()).contains("Show the log", "Show results").doesNotContain("private");
        complete(task.id().value(), 5, "Here is the log");
        controller.processDelivery(event);
        assertThat(controller.detail(task.id().value(), session).managerAcceptance()).isNull();
        assertThat(controller.consoleTasks(null, session).reworkTaskIds()).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(TaskController.ReworkOutcome.class)
    void manualResolutionPreservesTheDeliveryAndClosesOnlyItsRework(TaskController.ReworkOutcome outcome) throws Exception {
        var task = controller.create(new TaskController.Create(null, "Build", null, Set.of()), session);
        String id = task.id().value();
        var event = complete(id, 1, "Delivered");
        boolean confirmed = outcome == TaskController.ReworkOutcome.CONFIRMED;
        String verdict = confirmed ? "CHANGES_REQUIRED" : "INSUFFICIENT_EVIDENCE";
        when(manager.acceptTask(eq(OWNER), eq(id), anyMap())).thenReturn(
                new ManagerProfileSelection.Assessment("review", verdict, "Review feedback", null));
        controller.processDelivery(event);
        clearInvocations(manager);
        var before = controller.detail(id, session);
        assertThat(controller.consoleTasks(null, session).reworkTaskIds()).containsExactly(id);
        var input = new TaskController.ResolveRework(event.version(), outcome, confirmed ? "  Fixed elsewhere  " : null);
        assertThat(page(1, 20, "REWORK", "").total()).isOne();
        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/tasks/{id}/resolve-rework", id).session(session).contentType("application/json")
                        .content("{\"version\":" + input.version() + ",\"outcome\":\"" + outcome + "\""
                                + (confirmed ? ",\"reason\":\"  Fixed elsewhere  \"}" : "}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reworkResolution.outcome").value(outcome.name()));
        assertThat(page(1, 20, "REWORK", "").total()).isZero();
        assertThat(page(1, 20, "COMPLETED", "").total()).isOne();
        var closed = controller.detail(id, session);
        var resolution = closed.reworkResolution();
        assertThat(resolution.outcome()).isEqualTo(outcome);
        assertThat(resolution.actor()).isEqualTo(OWNER);
        assertThat(resolution.createdAt()).isPositive();
        assertThat(resolution.reason()).isEqualTo(confirmed ? "Fixed elsewhere" : "");
        assertThat(closed.managerAcceptance()).isEqualTo(before.managerAcceptance());
        assertThat(closed.attempts()).isEqualTo(before.attempts());
        assertThat(closed.task().instruction()).isEqualTo(task.instruction());
        assertThat(closed.task().state()).isEqualTo(TaskState.COMPLETED);
        assertThat(closed.editableInstruction()).isNull();
        assertThat(controller.consoleTasks(null, session).reworkTaskIds()).isEmpty();
        long version = closed.task().version();
        assertThat(version).isGreaterThan(event.version());
        assertThatThrownBy(() -> controller.resolveRework(id, input, session)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> controller.resolveRework(id, new TaskController.ResolveRework(version, outcome, null), session))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> controller.retry(id, new TaskController.Retry(version, "retry", null), session))
                .isInstanceOf(IllegalStateException.class);
        var request = new TaskController.Create(UUID.randomUUID().toString(), "Follow up", null, Set.of(task.id()));
        assertThatThrownBy(() -> controller.correctDelivery(id, new TaskController.Correction(version, "fix", request), session))
                .isInstanceOf(IllegalStateException.class);
        controller.processDelivery(event);
        assertThat(controller.detail(id, session).reworkResolution()).isEqualTo(resolution);
        assertThat(controller.list(null, session)).hasSize(1);
        verifyNoInteractions(manager);
    }

    @Test void reworkFilterIncludesRequestedChangesButNotAcceptedOrPendingDeliveries() {
        for (String verdict : List.of("CHANGES_REQUIRED", "ACCEPTED", "PENDING")) {
            var task = controller.create(new TaskController.Create(null, verdict, null, Set.of()), session);
            String id = task.id().value();
            var event = complete(id, 1, "Done");
            if (!verdict.equals("PENDING")) {
                when(manager.acceptTask(eq(OWNER), eq(id), anyMap())).thenReturn(
                        new ManagerProfileSelection.Assessment(id, verdict, "Review", null));
                controller.processDelivery(event);
            }
            if (!verdict.equals("CHANGES_REQUIRED")) {
                var close = new TaskController.ResolveRework(event.version(), TaskController.ReworkOutcome.CONFIRMED, null);
                assertThatThrownBy(() -> controller.resolveRework(id, close, session)).isInstanceOf(IllegalStateException.class);
            }
        }
        var console = controller.consoleTasks(null, session);
        var changes = console.tasks().stream().filter(t -> t.instruction().equals("CHANGES_REQUIRED")).findFirst().orElseThrow();
        assertThat(console.reworkTaskIds()).containsExactly(changes.id().value());
    }

    @Test void assignedReviewerReturnsOneDecisionAndDoesNotStartAnotherReview() {
        var reviewer = new TeamMembers.Profile("audit", 1, "Audit", "Check evidence", List.of(), "", "ACTIVE", null);
        when(members.forRun(OWNER, "audit", List.of())).thenReturn(reviewer);
        when(members.get(OWNER, "audit")).thenReturn(reviewer);
        when(members.context(reviewer)).thenReturn("\nReview");
        var task = controller.create(new TaskController.Create(null,"Report",null,Set.of(),null,false,
                List.of(),null,null,null,null,"audit"),session);
        var id = task.id().value();
        var event = complete(id, 1, "Done");
        controller.processDelivery(event);
        controller.processDelivery(event);
        String review = controller.detail(id,session).reviewTaskId();
        assertThat(controller.detail(review,session).reviewTask()).isTrue();
        controller.processDelivery(complete(review, 1, "{\"verdict\":\"INSUFFICIENT_EVIDENCE\",\"reason\":\"Missing data\"}"));
        var detail = controller.detail(id, session);
        assertThat(detail.managerAcceptance().reason()).isEqualTo("Missing data");
        assertThat(controller.consoleTasks(null, session).reworkTaskIds()).containsExactly(id);
        assertThat(controller.list(null, session)).hasSize(2);
        verifyNoInteractions(manager);
        controller.create(new TaskController.Create(null, "Dependent", null, Set.of(new TaskId(id))), session);
        assertThat(controller.detail(id, session).correctionRequired()).isTrue();
        assertThatThrownBy(() -> controller.retry(id, new TaskController.Retry(event.version(),"fix",null),session))
                .isInstanceOf(IllegalStateException.class);
        var request = new TaskController.Create(UUID.randomUUID().toString(), "Supply evidence", null, Set.of(task.id()));
        var correction = controller.correctDelivery(id, new TaskController.Correction(event.version(),"fix",request), session);
        assertThat(controller.detail(id, session).correctionTaskId()).isEqualTo(correction.id().value());
        var close = new TaskController.ResolveRework(controller.detail(id, session).task().version(),
                TaskController.ReworkOutcome.CANCELLED, null);
        assertThatThrownBy(() -> controller.resolveRework(id, close, session)).isInstanceOf(IllegalStateException.class);
        assertThat(controller.consoleTasks(null, session).reworkTaskIds()).isEmpty();
    }
}
