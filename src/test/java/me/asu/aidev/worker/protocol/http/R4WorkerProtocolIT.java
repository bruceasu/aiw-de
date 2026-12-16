package me.asu.aidev.worker.protocol.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.application.TaskController;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.testsupport.DatabaseTestCleaner;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("sqlite")
class R4WorkerProtocolIT {
    private final java.util.Map<String,String> tokens = new java.util.HashMap<>();
    private static final Path DB;
    static {
        try {
            DB = Files.createTempFile("r4-worker-protocol-", ".db");
            Files.deleteIfExists(DB);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB.toAbsolutePath());
        registry.add("aiwde.remote-access", () -> "true");
        registry.add("aiwde.web-console.auth.password", () -> "test-console-password");
        registry.add("aiwde.plans.temporary-root", () -> DB.toString() + "-locations");
        registry.add("aiwde.plans.execution-store-id", () -> "r4-fixture");
    }

    @LocalServerPort int port;
    @Autowired WorkTaskService taskService;
    @Autowired TaskController direct;
    @Autowired me.asu.aidev.execution.application.TaskExecutionService execution;
    @Autowired me.asu.aidev.webconsole.security.WebConsoleSecurityService console;
    @Autowired org.springframework.web.context.WebApplicationContext web;
    @Autowired JdbcTemplate jdbc;
    @Autowired me.asu.aidev.authority.WorkerAccess access;
    private final ObjectMapper json = new ObjectMapper();

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void clearDatabase() {
        DatabaseTestCleaner.clear(jdbc);
        tokens.clear();
        for(String worker:java.util.List.of("r4-codex-1","r4-python-only"))tokens.put(worker,access.create("web:admin",new me.asu.aidev.authority.WorkerAccess.Create(java.util.UUID.randomUUID().toString(),worker,"test")).token());
    }

    @Test
    void externalWorkerCanClaimExecuteAndPersistCodexSession() throws Exception {
        TaskId taskId = new TaskId("R4-PROTOCOL-1");
        taskService.create(new CreateWorkTaskCommand(
                taskId,
                TaskType.IMPLEMENTATION,
                "WORK_ITEM",
                "WI-R4-1",
                Set.of("coding", "java"),
                "coding",
                "Create the requested Java implementation and run the relevant tests.",
                TaskPriority.HIGH,
                Set.of()));

        assertThat(post("/workers/register", """
                {"workerId":"r4-codex-1","runtimeType":"codex-python-sdk","capabilities":["coding","java","maven"],"maxConcurrency":1}
                """, false).statusCode()).isEqualTo(401);

        assertThat(post("/workers/register", """
                {"workerId":"r4-codex-1","runtimeType":"codex-python-sdk","capabilities":["coding","java","maven"],"maxConcurrency":1}
                """, true).statusCode()).isEqualTo(200);

        HttpResponse<String> claim = post("/tasks/claim", "{\"workerId\":\"r4-codex-1\"}", true);
        assertThat(claim.statusCode()).isEqualTo(200);
        JsonNode claimed = json.readTree(claim.body());
        assertThat(claimed.path("taskId").asText()).isEqualTo(taskId.value());
        assertThat(claimed.path("instruction").asText()).contains("Java implementation");
        assertThat(claimed.path("attemptNo").asInt()).isEqualTo(1);

        String lease = claimed.path("leaseToken").asText();
        String action = json.writeValueAsString(new WorkerProtocolV1Controller.LeaseActionRequest(
                "r4-codex-1", lease, null));
        assertThat(post("/tasks/" + taskId.value() + "/start", action, true).statusCode()).isEqualTo(200);

        String sessionAction = json.writeValueAsString(new WorkerProtocolV1Controller.LeaseActionRequest(
                "r4-codex-1", lease, "thr_r4_test_123"));
        assertThat(post("/tasks/" + taskId.value() + "/heartbeat", sessionAction, true).statusCode()).isEqualTo(200);

        HttpResponse<String> complete = post("/tasks/" + taskId.value() + "/complete", sessionAction, true);
        assertThat(complete.statusCode()).isEqualTo(200);
        assertThat(taskService.get(taskId).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(jdbc.queryForObject(
                "SELECT external_session_id FROM execution_attempt WHERE task_id=?", String.class, taskId.value()))
                .isEqualTo("thr_r4_test_123");
        assertThat(jdbc.queryForObject(
                "SELECT state FROM execution_attempt WHERE task_id=?", String.class, taskId.value()))
                .isEqualTo("COMPLETED");
    }

    @Test
    void claimReturnsNoContentWhenNoCompatibleTaskExists() throws Exception {
        assertThat(post("/workers/register", """
                {"workerId":"r4-python-only","runtimeType":"test","capabilities":["python"],"maxConcurrency":1}
                """, true).statusCode()).isEqualTo(200);

        TaskId taskId = new TaskId("R4-NO-MATCH-1");
        taskService.create(new CreateWorkTaskCommand(
                taskId, TaskType.IMPLEMENTATION, "WORK_ITEM", "WI-R4-NO-MATCH",
                Set.of("java"), "coding", "Implement the Java task.", TaskPriority.NORMAL, Set.of()));

        HttpResponse<String> claim = post("/tasks/claim", "{\"workerId\":\"r4-python-only\"}", true);
        assertThat(claim.statusCode()).isEqualTo(204);
        assertThat(taskService.get(taskId).state()).isEqualTo(TaskState.READY);
    }

    @Test
    void directTasksUseExistingWorkerLifecycleAndHandoff() throws Exception {
        var browserSession = new org.springframework.mock.web.MockHttpSession();
        console.login(browserSession);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/tasks"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/tasks").session(browserSession)
                .contentType("application/json").content("{\"instruction\":\"No CSRF token\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/ui/direct-tasks").session(browserSession))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(org.hamcrest.Matchers.containsString("direct-create")));
        var parent = direct.create(new TaskController.Create("c72be200-7f21-4021-9dac-edbac1ee9fc2", null, "Prepare a report", null, Set.of()), browserSession);
        var child = direct.create(new TaskController.Create(null, null, "Review the report", null, Set.of(parent.id())), browserSession);
        assertThat(child.state()).isEqualTo(TaskState.BLOCKED);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/tasks/{id}", child.id().value()).session(browserSession))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.dependsOn[0].value").value(parent.id().value()));
        var store = "handoff-store:" + me.asu.aidev.authority.AuthorityRepository.hash("r4-fixture");
        assertThat(post("/workers/register", json.writeValueAsString(java.util.Map.of(
                "workerId", "r4-codex-1", "runtimeType", "pi-core:codex:task", "maxConcurrency", 1,
                "capabilities", Set.of("general-agent-v1", "general-work", "skill-files-v1", store))), true).statusCode()).isEqualTo(200);
        var claim = claimDirect(parent.id());
        assertThat(claim.path("skillFiles").path("packages").isArray()).isTrue();
        var failure = directLease(claim);
        failure.put("failureCategory", "OUTPUT_INVALID");
        assertThat(post("/tasks/" + parent.id().value() + "/fail", json.writeValueAsString(failure), true).statusCode()).isEqualTo(200);
        var failed = direct.detail(parent.id().value(), browserSession);
        assertThat(failed.task().state()).isEqualTo(TaskState.FAILED);
        assertThat(taskService.get(child.id()).state()).isEqualTo(TaskState.BLOCKED);
        direct.retry(parent.id().value(), new TaskController.Change(failed.task().version(), "Output format corrected"), browserSession);
        var second = claimDirect(parent.id());
        assertThat(second.path("attemptId").asText()).isNotEqualTo(claim.path("attemptId").asText());
        var result = directLease(second);
        var manifest = ".ai/handoffs/" + me.asu.aidev.authority.AuthorityRepository.hash(parent.id().value()) + "/"
                + me.asu.aidev.authority.AuthorityRepository.hash(second.path("attemptId").asText()) + "/manifest.json";
        result.put("report", java.util.Map.of("verdict", "PASS", "summary", "Report saved"));
        result.put("handoff", java.util.Map.of("manifest", manifest, "sha256", "a".repeat(64)));
        String complete = "/tasks/" + parent.id().value() + "/complete";
        assertThat(post(complete, json.writeValueAsString(result), true).statusCode()).isEqualTo(200);
        post(complete, json.writeValueAsString(result), true);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_handoff WHERE task_id=?", Integer.class, parent.id().value())).isOne();
        assertThat(direct.detail(parent.id().value(), browserSession).attempts()).extracting(TaskController.Attempt::state)
                .containsExactly("COMPLETED", "FAILED");
        var input = claimDirect(child.id());
        assertThat(input.path("inputs").get(0).path("handoff").path("manifest").asText()).isEqualTo(manifest);
        var running = direct.detail(child.id().value(), browserSession);
        direct.cancel(child.id().value(), new TaskController.Change(running.task().version(), "No further review needed"), browserSession);
        String lease = json.writeValueAsString(directLease(input));
        var heartbeat = post("/tasks/" + child.id().value() + "/heartbeat", lease, true);
        assertThat(json.readTree(heartbeat.body()).path("stopRequested").asBoolean()).isTrue();
        String stop = "/tasks/" + child.id().value() + "/stop-acknowledgement";
        assertThat(post(stop, lease, true).statusCode()).isEqualTo(200);
        assertThat(post(stop, lease, true).statusCode()).isEqualTo(200);
        var cancelled = direct.detail(child.id().value(), browserSession);
        assertThat(cancelled.task().state()).isEqualTo(TaskState.CANCELLED);
        assertThat(cancelled.attempts().getFirst().stopAcknowledged()).isTrue();

        var outsider = new org.springframework.mock.web.MockHttpSession();
        console.login(outsider);
        outsider.setAttribute(me.asu.aidev.webconsole.security.WebConsoleSecurityService.SESSION_USERNAME, "another-owner");
        assertThatThrownBy(() -> direct.detail(parent.id().value(), outsider)).isInstanceOf(java.util.NoSuchElementException.class);
        assertThatThrownBy(() -> direct.create(new TaskController.Create(null, null, "Read a private result", null, Set.of(parent.id())), outsider))
                .isInstanceOf(java.util.NoSuchElementException.class);

        var expiring = direct.create(new TaskController.Create(null, null, "Late response", null, Set.of()), browserSession);
        var expired = claimDirect(expiring.id());
        jdbc.update("UPDATE work_task SET lease_acquired_at_epoch_ms=0,lease_expires_at_epoch_ms=1 WHERE id=?", expiring.id().value());
        var late = directLease(expired);
        late.put("report", java.util.Map.of("verdict", "PASS", "summary", "Late report"));
        var expiredManifest = ".ai/handoffs/" + me.asu.aidev.authority.AuthorityRepository.hash(expiring.id().value()) + "/"
                + me.asu.aidev.authority.AuthorityRepository.hash(expired.path("attemptId").asText()) + "/manifest.json";
        late.put("handoff", java.util.Map.of("manifest", expiredManifest, "sha256", "b".repeat(64)));
        assertThat(post("/tasks/" + expiring.id().value() + "/complete", json.writeValueAsString(late), true).statusCode()).isGreaterThanOrEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM execution_handoff WHERE task_id=?", Integer.class, expiring.id().value())).isZero();
        execution.recoverExpiredLeases(100);
        var uncertain = direct.detail(expiring.id().value(), browserSession);
        assertThat(uncertain.task().state()).isEqualTo(TaskState.FAILED);
        assertThat(uncertain.attempts().getFirst().state()).isEqualTo("EXPIRED");
        assertThatThrownBy(() -> direct.retry(expiring.id().value(),
                new TaskController.Change(uncertain.task().version(), "Retry unknown result"), browserSession))
                .isInstanceOf(IllegalStateException.class);
    }

    private JsonNode claimDirect(TaskId expected) throws Exception {
        var response = post("/tasks/claim", "{\"workerId\":\"r4-codex-1\"}", true);
        assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(200);
        var claim = json.readTree(response.body());
        assertThat(claim.path("taskId").asText()).isEqualTo(expected.value());
        var started = post("/tasks/" + expected.value() + "/start", json.writeValueAsString(directLease(claim)), true);
        assertThat(started.statusCode()).withFailMessage(started.body()).isEqualTo(200);
        return claim;
    }

    private static java.util.Map<String,Object> directLease(JsonNode claim) {
        var lease = new java.util.HashMap<String,Object>();
        lease.put("workerId", "r4-codex-1");
        lease.put("leaseToken", claim.path("leaseToken").asText());
        return lease;
    }

    private HttpResponse<String> post(String path, String body, boolean authenticated) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/r1/worker-protocol/v1" + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        if (authenticated) builder.header("Authorization", "Bearer " + tokens.get(json.readTree(body).path("workerId").asText()));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
