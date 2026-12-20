package me.asu.aidev.worker.protocol.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.execution.guard.GuardContract;
import me.asu.aidev.execution.guard.ToolApprovals;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import me.asu.aidev.worker.application.TeamMembers;
import me.asu.aidev.work.domain.TaskMaterial;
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
        registry.add("aiwde.shared-tools.http-endpoints", () -> "https://fixture.invalid/lookup");
    }

    @LocalServerPort int port;
    @Autowired WorkTaskService taskService;
    @Autowired TeamMembers members;
    @Autowired me.asu.aidev.worker.application.MemberReviews reviews;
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
        jdbc.update("DELETE FROM worker_team_review");
        jdbc.update("DELETE FROM work_task_control_event");
        jdbc.update("DELETE FROM execution_task_skills");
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
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/ui/tasks").session(browserSession))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(org.hamcrest.Matchers.containsString("task-create")));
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
        var retried = direct.retry(parent.id().value(), new TaskController.Retry(
                failed.task().version(), "Output format corrected", "Include the source date."), browserSession);
        assertThat(retried.task().id()).isEqualTo(parent.id());
        assertThat(retried.task().instructionRevision()).isEqualTo(failed.task().instructionRevision() + 1);
        var second = claimDirect(parent.id());
        assertThat(second.path("attemptId").asText()).isNotEqualTo(claim.path("attemptId").asText());
        assertThat(second.path("instruction").asText()).isEqualTo("Include the source date.");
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
                new TaskController.Retry(uncertain.task().version(), "Retry unknown result", null), browserSession))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void roleTaskFreezesSkillsAndReferencesAndWaitsForCompatibleWorker() throws Exception {
        var browser = new org.springframework.mock.web.MockHttpSession();
        console.login(browser);
        String actor = console.actor(browser);
        String memberId = "member-" + UUID.randomUUID();
        var settings = new TeamMembers.Settings(null, null, List.of(),
                List.of(new TaskMaterial("knowledge", "Brief notes", "Use the reporting date.", null)), List.of(),
                null, List.of("task-materials-v1"), "Include open decisions.");
        var role = members.save(actor, new TeamMembers.Save(memberId, 0, "Brief writer",
                "Write a weekly brief.", List.of("engineering-artifact-protocol"), "", settings));
        var create = new TaskController.Create(UUID.randomUUID().toString(), null, "Prepare this week's brief",
                "Use three bullets.", Set.of(), memberId);

        var outsider = new org.springframework.mock.web.MockHttpSession();
        console.login(outsider);
        outsider.setAttribute(me.asu.aidev.webconsole.security.WebConsoleSecurityService.SESSION_USERNAME, "another-owner");
        assertThatThrownBy(() -> direct.create(create, outsider)).isInstanceOf(java.util.NoSuchElementException.class);
        var task = direct.create(create, browser);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/ui/tasks")
                        .param("member", memberId).session(browser))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(
                        org.hamcrest.Matchers.containsString("Brief writer")));
        var edited = members.save(actor, new TeamMembers.Save(memberId, role.revision(), "New role name",
                "New responsibilities.", List.of(), "", null));
        assertThat(direct.create(create, browser).id()).isEqualTo(task.id());
        assertThat(direct.detail(task.id().value(), browser).role().revision()).isEqualTo(role.revision());
        assertThatThrownBy(() -> direct.create(new TaskController.Create(create.requestId(), null,
                create.instruction(), create.acceptance(), Set.of()), browser)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> members.state(actor, memberId, edited.revision(), "archive"))
                .isInstanceOf(IllegalStateException.class);
        var stopped = members.state(actor, memberId, edited.revision(), "stop");

        String store = "handoff-store:" + me.asu.aidev.authority.AuthorityRepository.hash("r4-fixture");
        assertThat(post("/workers/register", json.writeValueAsString(Map.of("workerId", "r4-python-only",
                "runtimeType", "pi-core:codex:task", "maxConcurrency", 1,
                "capabilities", Set.of("general-agent-v1", "general-work", "skill-files-v1", store))), true).statusCode()).isEqualTo(200);
        assertThat(post("/workers/register", json.writeValueAsString(Map.of("workerId", "r4-codex-1",
                "runtimeType", "pi-core:codex:task", "maxConcurrency", 1,
                "capabilities", Set.of("general-agent-v1", "general-work", "skill-files-v1", "task-materials-v1", store))), true).statusCode()).isEqualTo(200);
        assertThat(post("/tasks/claim", "{\"workerId\":\"r4-codex-1\"}", true).statusCode()).isEqualTo(204);
        members.state(actor, memberId, stopped.revision(), "resume");
        assertThat(post("/tasks/claim", "{\"workerId\":\"r4-python-only\"}", true).statusCode()).isEqualTo(204);
        var claim = claimDirect(task.id());
        assertThat(claim.path("instruction").asText()).contains("Brief writer", "Write a weekly brief.",
                "Use three bullets.", "Include open decisions.").doesNotContain("New role name", "New responsibilities.");
        assertThat(claim.path("skillFiles").path("packages").get(0).path("ref").asText()).isEqualTo("engineering-artifact-protocol");
        assertThat(claim.path("referenceMaterials").get(0).path("content").asText()).isEqualTo("Use the reporting date.");
        var complete = directLease(claim);
        complete.put("report", Map.of("verdict", "PASS", "summary", "Weekly brief prepared"));
        var manifest = ".ai/handoffs/" + me.asu.aidev.authority.AuthorityRepository.hash(task.id().value()) + "/"
                + me.asu.aidev.authority.AuthorityRepository.hash(claim.path("attemptId").asText()) + "/manifest.json";
        complete.put("handoff", Map.of("manifest", manifest, "sha256", "a".repeat(64)));
        var response = post("/tasks/" + task.id().value() + "/complete", json.writeValueAsString(complete), true);
        assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(200);
        assertThat(direct.detail(task.id().value(), browser).attempts().getFirst().summary()).isEqualTo("Weekly brief prepared");
        var evidence = reviews.page(actor, memberId, "PENDING", 0).cases().getFirst();
        assertThat(evidence.evidence().taskId()).isEqualTo(task.id().value());
        assertThat(evidence.evidence().runId()).isNull();
        var review = reviews.decide(actor, memberId, new me.asu.aidev.worker.application.MemberReviews.Decision(
                evidence.evidence().attemptId(), evidence.evidenceDigest(), 0, "PASS",
                "The open decisions are present.", "Keep an explicit decision checklist."));
        var current = members.get(actor, memberId);
        var lesson = new TeamMembers.Experience(task.id().value(), review.lesson(),
                new TeamMembers.ReviewSource(evidence.evidence().attemptId(), review.revision()));
        var adopted = members.save(actor, new TeamMembers.Save(memberId, current.revision(), current.name(),
                current.purpose(), current.skills(), current.notes(),
                new TeamMembers.Settings(null, null, List.of(), List.of(), List.of(lesson))));
        assertThat(adopted.settings().experience()).containsExactly(lesson);
        assertThat(reviews.page(actor, memberId, "REVIEWED", 0).counts().agreements()).isEqualTo(1);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void workspaceTaskUsesItsOwnGuardPolicyAndDeliveryScope() throws Exception {
        var browser = new org.springframework.mock.web.MockHttpSession();
        console.login(browser);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/skills"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/skills/builtin").session(browser))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/skills").session(browser)
                        .contentType("application/json").content("{}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/r1/workflows/skills").session(browser))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        String requestId = UUID.randomUUID().toString();
        var submitted = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/tasks")
                .session(browser).header("X-CSRF-Token", console.ensureCsrf(browser))
                .contentType("application/json").content(json.writeValueAsString(Map.of(
                        "requestId", requestId, "workspace", true, "instruction", "Create a small text file.")));
        var first = mvc.perform(submitted)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse().getContentAsString();
        String taskId = json.readTree(first).path("id").path("value").asText();
        var task = taskService.get(new TaskId(taskId));
        assertThat(task.subjectType()).isEqualTo(WorkTaskService.USER_TASK);
        assertThat(task.repositoryRef()).isEqualTo("workspace");
        assertThat(task.requiredCapabilities()).contains("workspace-work", "execution-guard-v1")
                .anyMatch(value -> value.startsWith("handoff-store:"));
        var context = web.getBean(me.asu.aidev.execution.guard.ExecutionGuard.class).context(taskId);
        assertThat(context.planId()).isEqualTo(taskId);
        assertThat(context.originalPolicy().rules()).extracting(rule -> rule.tool().name())
                .containsExactlyInAnyOrder("READ", "SEARCH", "WRITE", "MODEL");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flexible_workflow_plan WHERE id=?", Integer.class, taskId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM workflow_execution WHERE id=?", Integer.class, taskId)).isZero();
        mvc.perform(submitted)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.id.value").value(taskId));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void workspaceCheckNeedsApprovalAndExactReceiptInTheContinuation() throws Exception {
        var browser = new org.springframework.mock.web.MockHttpSession();
        console.login(browser);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web).build();
        String csrf = console.ensureCsrf(browser);
        var command = new GuardContract.Command("unit", List.of("python", "-m", "unittest"),
                ".", "workspace", 10000, 4096, 268435456, 8);
        var catalog=web.getBean(me.asu.aidev.execution.tools.SharedToolCatalog.class);
        var shared=web.getBean(me.asu.aidev.execution.tools.SharedToolAccess.class);
        catalog.save("web:admin",new me.asu.aidev.execution.tools.SharedToolCatalog.Edit(
                "fixture-lookup",0,me.asu.aidev.execution.tools.SharedToolCatalog.Kind.HTTP,
                "Fixture lookup","Reads synthetic fixture data","https://fixture.invalid/lookup","lookup","GET",
                Map.of("type","object","properties",Map.of()),true));
        var tool = new me.asu.aidev.execution.tools.SharedToolAccess.Ref("fixture-lookup",1);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/ui/tasks").session(browser))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(
                        org.hamcrest.Matchers.containsString("Fixture lookup")));
        var submitted = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/tasks")
                        .session(browser).header("X-CSRF-Token", csrf).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("workspace", true, "instruction", "Verify the sample.",
                                "requiredChecks", List.of(command), "sharedTools", List.of(tool)))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        String task = json.readTree(submitted.getResponse().getContentAsString()).path("id").path("value").asText();
        var guard = web.getBean(me.asu.aidev.execution.guard.ExecutionGuard.class);
        var context = guard.context(task);
        var capabilities = new java.util.HashSet<>(taskService.get(new TaskId(task)).requiredCapabilities());
        context.snapshot().references().stream().filter(ref -> ref.kind().equals("worker-profile")).forEach(ref ->
                capabilities.add("fixed-worker-profile:" + ref.id() + ":" + ref.sha256()));
        workerRequest(mvc, "/workers/register", Map.of("workerId", "r4-codex-1", "runtimeType", "openai-agents:task",
                "maxConcurrency", 1, "capabilities", capabilities), 200);

        var first = workerRequest(mvc, "/tasks/claim", Map.of("workerId", "r4-codex-1"), 200);
        workerRequest(mvc, "/tasks/" + task + "/start", directLease(first), 200);
        assertThat(first.path("requiredCheckIds").get(0).asText()).isEqualTo(command.id());
        var lease = new GuardContract.Lease("r4-codex-1", first.path("attemptId").asText(), first.path("leaseToken").asText());
        String version = ToolApprovals.commandDigest(command);
        String contentHash = "a".repeat(64);
        var operation = new GuardContract.Begin(GuardContract.PROTOCOL, context.instanceId(), lease, "unit-op",
                GuardContract.Tool.COMMAND, "workspace", "unit", contentHash, 1);
        workerRequest(mvc, "/tasks/" + task + "/operations/begin", operation, 403);

        String approval = "approval-" + UUID.randomUUID();
        var checkpoint = new GuardContract.FrozenRef("tool-approval", approval, "r1", contentHash);
        var handoff = directLease(first);
        handoff.put("handoff", Map.of("manifest", ".ai/handoffs/" + AuthorityRepository.hash(task) + "/"
                + AuthorityRepository.hash(lease.attemptId()) + "/manifest.json", "sha256", contentHash));
        workerRequest(mvc, "/tasks/" + task + "/handoff", handoff, 200);
        var binding = new ToolApprovals.Binding(ToolApprovals.PROTOCOL, approval, operation,
                ToolApprovals.Action.EXECUTE_COMMAND, contentHash, version, System.currentTimeMillis()+60_000, false,
                command, checkpoint);
        var pending = workerRequest(mvc, "/tasks/" + task + "/operations/approval", binding, 200);
        workerRequest(mvc, "/tasks/" + task + "/yield/ack", new GuardContract.Yield(lease, approval, checkpoint), 200);
        var decision = new ToolApprovals.Decision(approval, pending.path("revision").asLong(),
                pending.path("bindingDigest").asText(), true);
        var approved = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/r1/authority/execution-tool-approvals/decide").session(browser)
                        .header("X-CSRF-Token", csrf).contentType("application/json").content(json.writeValueAsString(decision)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        String next = json.readTree(approved.getResponse().getContentAsString()).path("successorTaskId").asText();
        assertThat(next).startsWith(task + "-resume-");
        assertThat(direct.detail(task, browser).successorTaskId()).isEqualTo(next);
        assertThat(shared.bindings(next)).containsExactly(tool);
        shared.revoke("web:admin",task,tool);
        assertThat(shared.bindings(next)).isEmpty();
        assertThat(shared.originalBindings(next)).containsExactly(tool);
        var resumed = workerRequest(mvc, "/tasks/claim", Map.of("workerId", "r4-codex-1"), 200);
        assertThat(resumed.path("taskId").asText()).isEqualTo(next);
        assertThat(resumed.path("planId").asText()).isEqualTo(task);
        assertThat(resumed.path("location").asText()).isEqualTo(first.path("location").asText());
        workerRequest(mvc, "/tasks/" + next + "/start", directLease(resumed), 200);
        var secondLease = new GuardContract.Lease("r4-codex-1", resumed.path("attemptId").asText(),
                resumed.path("leaseToken").asText());
        var permitted = new GuardContract.Begin(GuardContract.PROTOCOL, context.instanceId(), secondLease,
                operation.operationId(), operation.tool(), operation.repositoryRef(), operation.resource(),
                operation.parameterDigest(), 1);
        var consume = new ToolApprovals.Consume(approval, pending.path("bindingDigest").asText(), permitted,
                binding.action(), contentHash, version);
        assertThat(workerRequest(mvc, "/tasks/" + next + "/operations/approved-begin", consume, 200)
                .path("execute").asBoolean()).isTrue();
        workerRequest(mvc, "/tasks/" + next + "/operations/finish", new GuardContract.Finish(secondLease,
                operation.operationId(), "SUCCEEDED", contentHash, "unit-result.json", null), 200);

        var completion = directLease(resumed);
        completion.put("handoff", Map.of("manifest", ".ai/handoffs/" + AuthorityRepository.hash(next) + "/"
                + AuthorityRepository.hash(secondLease.attemptId()) + "/manifest.json", "sha256", contentHash));
        completion.put("report", Map.of("verdict", "PASS", "summary", "Check served."));
        workerRequest(mvc, "/tasks/" + next + "/complete", completion, 409);
        var reported = json.writeValueAsString(Map.of("commandId", "unit", "operationId", "unit-op",
                "outputDigest", contentHash, "exitCode", 0, "checkStatus", "passed"));
        var delivery = new GuardContract.Delivery("Task workspace", null, null, List.of(), List.of(reported),
                List.of(), List.of(), guard.context(next).snapshot().references());
        workerRequest(mvc, "/tasks/" + next + "/delivery", Map.of("lease", secondLease, "delivery", delivery), 200);
        jdbc.update("UPDATE execution_operation SET result_digest=? WHERE operation_id=?", "b".repeat(64), operation.operationId());
        assertThat(direct.detail(next, browser).attempts().getFirst().checks().getFirst().status()).isEqualTo("Not recorded");
        workerRequest(mvc, "/tasks/" + next + "/complete", completion, 409);
        jdbc.update("UPDATE execution_operation SET result_digest=? WHERE operation_id=?", contentHash, operation.operationId());
        assertThat(direct.detail(next, browser).attempts().getFirst().checks().getFirst().status()).isEqualTo("Check passed");
        workerRequest(mvc, "/tasks/" + next + "/complete", completion, 200);
        assertThat(taskService.get(new TaskId(next)).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flexible_workflow_plan WHERE id=?", Integer.class, task)).isZero();
        var dependent = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/tasks")
                        .session(browser).header("X-CSRF-Token", csrf).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("workspace", true, "instruction", "Read the verified handoff.",
                                "dependsOn", List.of(Map.of("value",task))))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        String dependentId = json.readTree(dependent.getResponse().getContentAsString()).path("id").path("value").asText();
        assertThat(guard.context(dependentId).snapshot().inputs()).extracting(input -> input.taskId().value()).containsExactly(next);
    }

    private JsonNode workerRequest(org.springframework.test.web.servlet.MockMvc mvc, String path, Object body, int expected) throws Exception {
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/r1/worker-protocol/v1" + path).header("Authorization", "Bearer " + tokens.get("r4-codex-1"))
                        .contentType("application/json").content(json.writeValueAsString(body)))
                .andReturn().getResponse();
        assertThat(result.getStatus()).as(path + " " + result.getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getContentAsString());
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
