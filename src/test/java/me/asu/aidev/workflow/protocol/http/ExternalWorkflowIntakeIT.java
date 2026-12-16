package me.asu.aidev.workflow.protocol.http;

import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.application.TaskClaimService;
import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.execution.domain.CompletionReport;
import me.asu.aidev.execution.domain.CompletionVerdict;
import me.asu.aidev.execution.skills.SkillFileContract;
import me.asu.aidev.testsupport.DatabaseTestCleaner;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.worker.application.RegisterWorkerCommand;
import me.asu.aidev.worker.application.WorkerService;
import me.asu.aidev.worker.domain.WorkerId;
import me.asu.aidev.work.port.WorkTaskRepository;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"aiwde.external-workflow.enabled=true", "AIW_EXTERNAL_WORKFLOW_TOKEN=test-token",
        "AIW_EXTERNAL_WORKFLOW_REQUEST_TOKEN=request-token", "aiwde.model-pricing.enabled=false",
        "aiwde.manager.automatic-diagnosis=false", "aiwde.lease-recovery.enabled=false",
        "aiwde.approval.telegram.enabled=false", "aiwde.questions.telegram.enabled=false"})
@ActiveProfiles("sqlite")
@DirtiesContext
class ExternalWorkflowIntakeIT {
    @TempDir static Path directory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + directory.resolve("events.db"));
        registry.add("aiwde.model-auth.directory", () -> directory.resolve("model-credentials").toString());
    }

    @Autowired ExternalWorkflowController controller;
    @Autowired WebApplicationContext context;
    @Autowired WebConsoleSecurityService security;
    @Autowired WorkTaskService tasks;
    @Autowired WorkTaskRepository repository;
    @Autowired WorkerService workers;
    @Autowired TaskClaimService claims;
    @Autowired TaskExecutionService executions;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clearDatabase() {
        jdbc.update("DELETE FROM work_task_control_event");
        jdbc.update("DELETE FROM execution_task_skills");
        jdbc.update("DELETE FROM external_workflow_receipt");
        DatabaseTestCleaner.clear(jdbc);
    }

    private static final String WORKFLOW = "weekly-report@v1";
    private static final String TOKEN = "test-token";
    private static final String REQUEST_TOKEN = "request-token";
    private static final ExternalWorkflowController.IntakeRequest INTAKE =
            new ExternalWorkflowController.IntakeRequest("general-work", "Prepare this week's report");

    private WorkerId registerWorker() {
        var worker = new WorkerId("report-writer");
        workers.register(new RegisterWorkerCommand(worker, "openai-api:offline", Set.of("general-work", SkillFileContract.CAPABILITY), 1));
        return worker;
    }

    private ExternalWorkflowController.Step step(String key, String... after) {
        return new ExternalWorkflowController.Step(key, "general-work", "Prepare " + key, null, null, List.of(after));
    }

    @Test
    void freshV1KeepsUnkeyedTasksSeparateFromExternalReceipts() {
        var source = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("fresh.db"));
        var flyway = Flyway.configure().dataSource(source).mixed(true).load();
        flyway.migrate();
        assertThat(flyway.info().applied()).extracting(info->info.getVersion().getVersion()).containsExactly("1");
        var legacy = new JdbcTemplate(source);
        legacy.update("""
                INSERT INTO work_task(id,task_type,state,subject_type,subject_id,priority,created_at_epoch_ms,updated_at_epoch_ms)
                VALUES('WF-old~check','EXTERNAL_WORK','READY',?,'WF-old',1,100,100)
                """, WORKFLOW);
        var before = legacy.queryForMap("SELECT * FROM work_task");
        flyway.validate();
        assertThat(legacy.queryForMap("SELECT * FROM work_task")).isEqualTo(before);
        assertThat(legacy.queryForObject("SELECT COUNT(*) FROM external_workflow_receipt", Integer.class)).isZero();
    }

    @Test
    void lostResponseAndNewConnectionRecoverTheOriginalTaskAndResult() throws Exception {
        var http = MockMvcBuilders.webAppContextSetup(context).build();
        var session = new MockHttpSession();
        security.login(session);
        String csrf = security.ensureCsrf(session);
        String path = "/api/r1/workflows/" + WORKFLOW + "/requests";
        String key = "client-a:weekly/42";
        String body = """
                {"capability":"general-work","instruction":"Prepare this week's report"}
                """;
        http.perform(post(path).session(session).header("X-Workflow-Token", REQUEST_TOKEN).header("Idempotency-Key", key)
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        http.perform(post(path).session(session).header("X-CSRF-Token", csrf)
                .header("X-Workflow-Token", REQUEST_TOKEN).header("Idempotency-Key", key)
                .contentType("application/json").content(body)).andExpect(status().isAccepted());
        var run = controller.request(WORKFLOW, REQUEST_TOKEN, key, INTAKE);
        var worker = registerWorker();
        var claim = claims.claimNext(worker).orElseThrow();
        var id = new TaskId(run.runId() + "~intake");
        assertThat(claim.task().id()).isEqualTo(id);
        executions.start(id, worker, claim.lease().token());
        assertThat(controller.request(WORKFLOW, REQUEST_TOKEN, key, INTAKE)).isEqualTo(run);
        assertThat(claims.claimNext(worker)).isEmpty();
        var report = new CompletionReport(CompletionVerdict.PASS, "Private report A");
        executions.complete(id, worker, claim.lease().token(), null, null, report);

        // A new controller and JDBC connection have no memory of the original delivery.
        var reopened = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("events.db")));
        var restarted = new ExternalWorkflowController(tasks, repository, new AuthorityRepository(reopened), security, TOKEN, REQUEST_TOKEN);
        assertThat(restarted.request(WORKFLOW, REQUEST_TOKEN, key, INTAKE)).isEqualTo(run);
        var status = restarted.status(WORKFLOW, run.runId(), TOKEN).getBody();
        assertThat(status.state()).isEqualTo("COMPLETED");
        assertThat(status.steps()).containsExactly(new ExternalWorkflowController.StepStatus(
                id.value(), "COMPLETED", claim.attemptId().value(), "PASS", false));
        assertThatThrownBy(() -> executions.complete(id, worker, claim.lease().token(), null, null,
                new CompletionReport(CompletionVerdict.PASS, "Changed after completion"))).isInstanceOf(IllegalStateException.class);
        assertThat(reopened.queryForObject("SELECT completion_summary FROM execution_attempt", String.class)).isEqualTo(report.summary());
        assertThat(reopened.queryForObject("SELECT COUNT(*) FROM work_task", Integer.class)).isOne();
        assertThat(workers.get(worker).activeLeases()).isZero();

        http.perform(post(path).session(session).header("X-CSRF-Token", csrf)
                .header("X-Workflow-Token", REQUEST_TOKEN).header("Idempotency-Key", key)
                .contentType("application/json").content(body.replace("report", "invoice"))).andExpect(status().isConflict());
        http.perform(post(path).session(session).header("X-CSRF-Token", csrf)
                .header("X-Workflow-Token", TOKEN).header("Idempotency-Key", key)
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        http.perform(post(path).session(session).header("X-CSRF-Token", csrf)
                .header("X-Workflow-Token", REQUEST_TOKEN).header("Idempotency-Key", "bad key")
                .contentType("application/json").content(body)).andExpect(status().isBadRequest());
        String url = "/api/r1/workflows/" + WORKFLOW + "/runs/" + run.runId();
        http.perform(get(url).session(session).header("X-Workflow-Token", REQUEST_TOKEN)).andExpect(status().isForbidden());
        var response = http.perform(get(url).session(session).header("X-Workflow-Token", TOKEN))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getContentAsString()).contains(claim.attemptId().value(), "PASS")
                .doesNotContain(report.summary(), claim.lease().token().value());
        String reportUrl = url + "/attempts/" + claim.attemptId().value() + "/report";
        http.perform(get(reportUrl).header("X-Workflow-Token", TOKEN)
                .with(req -> { req.setRemoteAddr("192.0.2.7"); return req; })).andExpect(status().isUnauthorized());
        http.perform(get(reportUrl).session(session).header("X-Workflow-Token", REQUEST_TOKEN)).andExpect(status().isForbidden());
        http.perform(get(reportUrl.replace(WORKFLOW, "other-workflow@v1")).session(session).header("X-Workflow-Token", TOKEN))
                .andExpect(status().isNotFound());
        http.perform(get(reportUrl.replace(run.runId(), "WF-other")).session(session).header("X-Workflow-Token", TOKEN))
                .andExpect(status().isNotFound());
        var recovered = http.perform(get(reportUrl).session(session).header("X-Workflow-Token", TOKEN))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(recovered.getHeader("Cache-Control")).contains("no-store");
        assertThat(recovered.getContentAsString()).contains(report.summary(), id.value(), claim.attemptId().value())
                .doesNotContain(claim.lease().token().value(), INTAKE.instruction());
        assertThat(reopened.queryForMap("SELECT * FROM external_workflow_receipt").toString())
                .doesNotContain(key, INTAKE.instruction(), REQUEST_TOKEN);
    }

    @Test
    void oneCommittedPlanSurvivesConcurrentSubmissionsAndPartialFailureRollsBack() throws Exception {
        var bad = new ExternalWorkflowController.StartRequest(List.of(step("draft"), step("review", "missing")));
        assertThatThrownBy(() -> controller.start(WORKFLOW, TOKEN, "event-1", bad)).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM external_workflow_receipt", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Integer.class)).isZero();

        var plan = new ExternalWorkflowController.StartRequest(List.of(step("draft"), step("review", "draft")));
        var start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<ExternalWorkflowController.StartResponse> send = () -> {
            start.await();
            return controller.start(WORKFLOW, TOKEN, "event-1", plan);
        };
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var one = pool.submit(send);
            var two = pool.submit(send);
            start.countDown();
            assertThat(one.get()).isEqualTo(two.get());
        }
        var original = controller.start(WORKFLOW, TOKEN, "event-1", plan);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_task_dependency", Integer.class)).isOne();
        assertThatThrownBy(() -> controller.start(WORKFLOW, TOKEN, "event-1",
                new ExternalWorkflowController.StartRequest(List.of(step("different")))))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(controller.start(WORKFLOW, TOKEN, "event-2", plan)).isNotEqualTo(original);
        assertThat(controller.start("monthly-report@v1", TOKEN, "event-1", plan).runId()).isNotEqualTo(original.runId());
        assertThat(controller.request(WORKFLOW, REQUEST_TOKEN, "event-1", INTAKE)).isNotEqualTo(original);
        assertThat(controller.start(WORKFLOW, TOKEN, null, plan)).isNotEqualTo(controller.start(WORKFLOW, TOKEN, null, plan));
    }

    @Test
    void intakePlanIsFixedAndOneCompletionUnblocksExactlyOneSuccessor() {
        var run = controller.request(WORKFLOW, REQUEST_TOKEN, "event-2", INTAKE);
        var worker = registerWorker();
        var claim = claims.claimNext(worker).orElseThrow();
        var intake = claim.task().id();
        executions.start(intake, worker, claim.lease().token());
        var plan = new ExternalWorkflowController.StartRequest(List.of(step("check"), step("publish", "check")));
        controller.addSteps(WORKFLOW, run.runId(), TOKEN, plan);
        var result = executions.complete(intake, worker, claim.lease().token());
        var check = new TaskId(run.runId() + "~check");
        assertThat(result.newlyReadyTaskIds()).containsExactly(check);
        assertThat(controller.addSteps(WORKFLOW, run.runId(), TOKEN, plan)).isEqualTo(run);
        var appended = new ExternalWorkflowController.StartRequest(List.of(step("check"), step("publish", "check"), step("extra")));
        assertThatThrownBy(() -> controller.addSteps(WORKFLOW, run.runId(), TOKEN, appended))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> executions.complete(intake, worker, claim.lease().token())).isInstanceOf(IllegalStateException.class);
        assertThat(controller.status(WORKFLOW, run.runId(), TOKEN).getBody().steps()).hasSize(3);
        assertThat(tasks.get(check).state()).isEqualTo(TaskState.READY);
        assertThat(tasks.get(new TaskId(run.runId() + "~publish")).state()).isEqualTo(TaskState.BLOCKED);
    }

    @Test
    void expiredClaimCanMoveButAnUnknownExternalEffectCannotRunAgain() {
        var plan = new ExternalWorkflowController.StartRequest(List.of(step("deliver"), step("follow-up", "deliver")));
        var run = controller.start(WORKFLOW, TOKEN, "delivery-3", plan);
        var worker = registerWorker();
        var first = claims.claimNext(worker).orElseThrow();
        var task = first.task().id();
        jdbc.update("UPDATE work_task SET lease_expires_at_epoch_ms=0 WHERE id=?", task.value());
        assertThat(executions.recoverExpiredLeases(10)).isOne();
        assertThat(tasks.get(task).state()).isEqualTo(TaskState.READY);
        var next = claims.claimNext(worker).orElseThrow();
        assertThat(next.attemptNo()).isEqualTo(2);
        executions.start(task, worker, next.lease().token());
        assertThatThrownBy(() -> executions.complete(task, worker, first.lease().token())).isInstanceOf(IllegalStateException.class);
        assertThat(tasks.get(task).state()).isEqualTo(TaskState.RUNNING);

        jdbc.update("UPDATE work_task SET lease_expires_at_epoch_ms=0 WHERE id=?", task.value());
        assertThat(controller.status(WORKFLOW, run.runId(), TOKEN).getBody().steps().getFirst().outcomeUnknown()).isTrue();
        assertThat(executions.recoverExpiredLeases(10)).isOne();
        assertThat(executions.recoverExpiredLeases(10)).isZero();
        assertThat(controller.start(WORKFLOW, TOKEN, "delivery-3", plan)).isEqualTo(run);
        assertThat(claims.claimNext(worker)).isEmpty();
        assertThatThrownBy(() -> executions.complete(task, worker, next.lease().token(), null, null,
                new CompletionReport(CompletionVerdict.PASS, "Late"))).isInstanceOf(IllegalStateException.class);
        assertThat(workers.get(worker).activeLeases()).isZero();
        var state = controller.status(WORKFLOW, run.runId(), TOKEN).getBody();
        assertThat(state.state()).isEqualTo("FAILED");
        assertThat(state.steps().getFirst()).isEqualTo(new ExternalWorkflowController.StepStatus(
                task.value(), "FAILED", next.attemptId().value(), null, true));
        assertThat(state.steps().getLast().state()).isEqualTo("BLOCKED");
        assertThat(jdbc.queryForObject("SELECT attempt_id FROM work_task_control_event WHERE action='EXTERNAL_OUTCOME_UNKNOWN'",
                String.class)).isEqualTo(next.attemptId().value());
    }

    @Test
    void lateStopAcknowledgementDoesNotReplayOrPermitANewPlan() {
        var run = controller.request(WORKFLOW, REQUEST_TOKEN, "event-4", INTAKE);
        var worker = registerWorker();
        var claim = claims.claimNext(worker).orElseThrow();
        var task = claim.task().id();
        executions.start(task, worker, claim.lease().token());
        executions.requestStop(task, "owner", "Verify the original delivery");
        var steps = new ExternalWorkflowController.StartRequest(List.of(step("late")));
        assertThatThrownBy(() -> controller.addSteps(WORKFLOW, run.runId(), TOKEN, steps))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        jdbc.update("UPDATE work_task SET lease_expires_at_epoch_ms=0 WHERE id=?", task.value());
        assertThat(executions.recoverExpiredLeases(10)).isZero();
        executions.acknowledgeStop(task, worker, claim.lease().token());
        executions.acknowledgeStop(task, worker, claim.lease().token());
        assertThat(workers.get(worker).activeLeases()).isZero();
        assertThat(claims.claimNext(worker)).isEmpty();
        assertThat(controller.request(WORKFLOW, REQUEST_TOKEN, "event-4", INTAKE)).isEqualTo(run);
        assertThat(controller.status(WORKFLOW, run.runId(), TOKEN).getBody().steps()).containsExactly(
                new ExternalWorkflowController.StepStatus(task.value(), "FAILED", claim.attemptId().value(), null, true));
    }

    @Test
    void anExplicitRedispatchStillRequiresAcknowledgingTheRisk() {
        var run = controller.request(WORKFLOW, REQUEST_TOKEN, "event-5", INTAKE);
        var worker = registerWorker();
        var first = claims.claimNext(worker).orElseThrow();
        var task = first.task().id();
        executions.start(task, worker, first.lease().token());
        executions.requestStop(task, "owner", "Check the original delivery");
        assertThatThrownBy(() -> executions.forceRequeue(task, "owner", "Retry", false))
                .isInstanceOf(IllegalArgumentException.class);
        executions.forceRequeue(task, "owner", "Verified the original request never reached the recipient", true);
        var next = claims.claimNext(worker).orElseThrow();
        assertThat(next.attemptNo()).isEqualTo(2);
        assertThat(next.task().id()).isEqualTo(task);
        assertThatThrownBy(() -> executions.acknowledgeStop(task, worker, first.lease().token()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(controller.request(WORKFLOW, REQUEST_TOKEN, "event-5", INTAKE)).isEqualTo(run);
        assertThat(tasks.get(task).state()).isEqualTo(TaskState.CLAIMED);
        assertThat(workers.get(worker).activeLeases()).isOne();
    }

    @Test
    void controlPlaneAcceptsRequestBeforeAcceptorProposesSteps() {
        String workflow = "demo-java-deploy@v1";
        var run = controller.request(workflow, "request-token", null,
                new ExternalWorkflowController.IntakeRequest("general-work", "{\"request\":1}"));
        TaskId intake = new TaskId(run.runId() + "~intake");
        TaskId pack = new TaskId(run.runId() + "~package");
        TaskId upload = new TaskId(run.runId() + "~upload");
        assertThat(tasks.get(intake).state()).isEqualTo(TaskState.READY);

        WorkerId worker = registerWorker();
        var claimed = claims.claimNext(worker).orElseThrow();
        assertThat(claimed.task().id()).isEqualTo(intake);
        executions.start(intake, worker, claimed.lease().token());

        var steps = new ExternalWorkflowController.StartRequest(List.of(
                new ExternalWorkflowController.Step("package", "general-work", "{}", "demo-app",
                        "0123456789abcdef0123456789abcdef01234567", List.of()),
                new ExternalWorkflowController.Step("upload", "general-work", "{}", null, null,
                        List.of("package"))));
        controller.addSteps(workflow, run.runId(), "test-token", steps);
        controller.addSteps(workflow, run.runId(), "test-token", steps);
        var changedPlan = new ExternalWorkflowController.StartRequest(List.of(
                steps.steps().get(0),
                new ExternalWorkflowController.Step("upload", "general-work", "{}", null, null,
                        List.of())));
        assertThatThrownBy(() -> controller.addSteps(workflow, run.runId(), "test-token", changedPlan))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("incompatible dependencies");
        assertThat(tasks.get(pack).state()).isEqualTo(TaskState.BLOCKED);
        assertThat(tasks.get(upload).state()).isEqualTo(TaskState.BLOCKED);

        executions.complete(intake, worker, claimed.lease().token());
        assertThat(tasks.get(pack).state()).isEqualTo(TaskState.READY);
        assertThat(tasks.get(upload).state()).isEqualTo(TaskState.BLOCKED);
    }
}
