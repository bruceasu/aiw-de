package me.asu.aidev.fleet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import me.asu.aidev.execution.application.TaskClaimService;
import me.asu.aidev.execution.application.TaskExecutionService;
import me.asu.aidev.fleet.application.FleetAdmissionBudgetService;
import me.asu.aidev.work.application.CreateWorkTaskCommand;
import me.asu.aidev.work.application.WorkTaskService;
import me.asu.aidev.work.domain.TaskId;
import me.asu.aidev.work.domain.TaskType;
import me.asu.aidev.work.domain.TaskPriority;
import me.asu.aidev.work.domain.TaskState;
import me.asu.aidev.worker.application.RegisterWorkerCommand;
import me.asu.aidev.worker.application.WorkerService;
import me.asu.aidev.worker.domain.WorkerId;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("sqlite")
class RuntimeFleetSchedulingControlIT {
    private static final Path DB;
    static {
        try {
            DB = Files.createTempFile("r8-s13-runtime-fleet-scheduling-", ".db");
            Files.deleteIfExists(DB);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB.toAbsolutePath());
        registry.add("aiwde.approval.policy.mode", () -> "MANUAL");
        registry.add("aiwde.fleet.max-parallelism", () -> "2");
    }

    @LocalServerPort int port;
    @Autowired WorkerService workers;
    @Autowired TaskClaimService claims;
    @Autowired TaskExecutionService executions;
    @Autowired WorkTaskService tasks;
    @Autowired FleetAdmissionBudgetService fleetBudget;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void runtimeFleetLimitContractsWithoutRevokingLeasesThenExpandsPersistsAndAudits() throws Exception {
        for (int i = 1; i <= 6; i++) start("r8s13-" + i);

        WorkerId worker = new WorkerId("r8s13-worker");
        workers.register(new RegisterWorkerCommand(
                worker, "test", Set.of("fleet-runtime", "skill-files-v1"), 6));

        var first = claims.claimNext(worker).orElseThrow();
        var second = claims.claimNext(worker).orElseThrow();
        assertThat(claims.claimNext(worker)).isEmpty();
        assertThat(fleetBudget.snapshot().activeLeases()).isEqualTo(2);

        JsonNode contracted = updateScheduling(1, "operator:r8s13", "reduce global pressure");
        assertThat(contracted.path("maxParallelism").asInt()).isEqualTo(1);
        assertThat(contracted.path("activeLeases").asInt()).isEqualTo(2);
        assertThat(contracted.path("availableSlots").asInt()).isZero();
        assertThat(contracted.path("overcommittedSlots").asInt()).isEqualTo(1);
        assertThat(contracted.path("saturated").asBoolean()).isTrue();
        assertThat(tasks.get(first.task().id()).state()).isEqualTo(TaskState.CLAIMED);
        assertThat(tasks.get(second.task().id()).state()).isEqualTo(TaskState.CLAIMED);
        assertThat(claims.claimNext(worker)).isEmpty();

        JsonNode dashboard = get("/api/r1/fleet/dashboard?detailLimit=20");
        assertThat(dashboard.path("admission").path("maxParallelism").asInt()).isEqualTo(1);
        assertThat(dashboard.path("admission").path("activeLeases").asInt()).isEqualTo(2);
        assertThat(dashboard.path("admission").path("overcommittedSlots").asInt()).isEqualTo(1);
        assertThat(dashboard.path("backlog").path("fleetAdmissionBlockedReady").asInt()).isGreaterThanOrEqualTo(1);

        // Contraction never revokes existing leases. Explicit operator control can release them.
        executions.forceRequeue(first.task().id(), "operator:r8s13", "release first lease for test", true);
        assertThat(fleetBudget.snapshot().activeLeases()).isEqualTo(1);
        assertThat(claims.claimNext(worker)).isEmpty(); // 1/1 is still saturated.

        executions.forceRequeue(second.task().id(), "operator:r8s13", "release second lease for test", true);
        assertThat(fleetBudget.snapshot().activeLeases()).isZero();
        assertThat(claims.claimNext(worker)).isPresent();
        assertThat(fleetBudget.snapshot().activeLeases()).isEqualTo(1);

        JsonNode expanded = updateScheduling(3, "operator:r8s13", "restore fleet capacity");
        assertThat(expanded.path("maxParallelism").asInt()).isEqualTo(3);
        assertThat(expanded.path("activeLeases").asInt()).isEqualTo(1);
        assertThat(expanded.path("availableSlots").asInt()).isEqualTo(2);
        assertThat(expanded.path("overcommittedSlots").asInt()).isZero();
        assertThat(claims.claimNext(worker)).isPresent();
        assertThat(claims.claimNext(worker)).isPresent();
        assertThat(fleetBudget.snapshot().activeLeases()).isEqualTo(3);
        assertThat(claims.claimNext(worker)).isEmpty();

        JsonNode eventsBeforeReplay = get("/api/r1/fleet/scheduling/events?limit=20");
        assertThat(eventsBeforeReplay.size()).isEqualTo(2);
        assertThat(eventsBeforeReplay.get(0).path("previousMaxParallelism").asInt()).isEqualTo(1);
        assertThat(eventsBeforeReplay.get(0).path("maxParallelism").asInt()).isEqualTo(3);
        assertThat(eventsBeforeReplay.get(1).path("previousMaxParallelism").asInt()).isEqualTo(2);
        assertThat(eventsBeforeReplay.get(1).path("maxParallelism").asInt()).isEqualTo(1);
        assertThat(eventsBeforeReplay.get(1).path("activeLeases").asInt()).isEqualTo(2);
        assertThat(eventsBeforeReplay.get(1).path("controlledBy").asText()).isEqualTo("operator:r8s13");

        // Same value is idempotent and does not append audit noise.
        updateScheduling(3, "operator:r8s13", "same value replay");
        assertThat(get("/api/r1/fleet/scheduling/events?limit=20").size()).isEqualTo(2);

        // Startup configuration is bootstrap-only after V13 initialization; runtime authority survives re-application.
        assertThat(fleetBudget.configureFromDeployment().maxParallelism()).isEqualTo(3);

        assertThatIllegalArgumentException().isThrownBy(() -> updateScheduling(65536, "operator:r8s13", "invalid"));
        assertThatIllegalArgumentException().isThrownBy(() -> updateScheduling(2, "  ", "invalid actor"));
    }

    private void start(String requestId) {
        tasks.create(new CreateWorkTaskCommand(new TaskId(requestId), TaskType.EXTERNAL_WORK,
                WorkTaskService.USER_TASK, "web:admin", Set.of("fleet-runtime"), "general-work",
                "Exercise runtime fleet scheduling " + requestId, TaskPriority.HIGH, Set.of()));
    }

    private JsonNode updateScheduling(int maxParallelism, String controlledBy, String reason) {
        return json.valueToTree(fleetBudget.updateMaxParallelism(maxParallelism, controlledBy, reason));
    }

    private JsonNode get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }
}
