package me.asu.aidev.webconsole;

import me.asu.aidev.worker.application.RegisterWorkerCommand;
import me.asu.aidev.worker.application.WorkerService;
import me.asu.aidev.worker.domain.WorkerId;
import me.asu.aidev.worker.domain.WorkerStatus;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("sqlite")
class R9WebConsoleOperationsIT {
    private static final Path DB;
    static {
        try {
            DB = Files.createTempFile("r9-web-console-ops-", ".db");
            Files.deleteIfExists(DB);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB.toAbsolutePath());
        registry.add("aiwde.approval.policy.mode", () -> "MANUAL");
        registry.add("aiwde.web-console.auth.enabled", () -> "false");
        registry.add("aiwde.web-console.auth.username", () -> "console-admin");
        registry.add("aiwde.web-console.auth.password", () -> "test-console-secret");
        registry.add("aiwde.web-console.auth.role", () -> "ADMIN");
        registry.add("spring.thymeleaf.cache", () -> "false");
    }

    @LocalServerPort int port;
    @Autowired WorkerService workers;

    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient http = HttpClient.newBuilder()
            .cookieHandler(cookies)
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @BeforeEach
    void signIn() throws Exception {
        var response = post("/ui/login", form(Map.of("username", "console-admin", "password", "test-console-secret")));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.uri().getPath()).isEqualTo("/ui");
    }

    @Test
    void browserConsoleControlsFleetSchedulingAndManagesWorker() throws Exception {
        HttpResponse<String> system = get("/ui/system");
        String csrf = csrf(system.body());
        HttpResponse<String> fleetUpdated = post("/ui/system/fleet-scheduling", form(Map.of(
                "_csrf", csrf, "maxParallelism", "2", "reason", "web console integration test")));
        assertThat(fleetUpdated.statusCode()).isEqualTo(200);
        assertThat(fleetUpdated.body()).contains("Fleet Scheduling Audit");

        workers.register(new RegisterWorkerCommand(new WorkerId("r9-ui-worker"), "java", Set.of("java", "maven"), 1));
        HttpResponse<String> workerPage = get("/ui/workers");
        csrf = csrf(workerPage.body());
        post("/ui/workers/r9-ui-worker/drain", form(Map.of("_csrf", csrf)));
        assertThat(workers.get(new WorkerId("r9-ui-worker")).status()).isEqualTo(WorkerStatus.DRAINING);

        workerPage = get("/ui/workers");
        csrf = csrf(workerPage.body());
        post("/ui/workers/r9-ui-worker/offline", form(Map.of("_csrf", csrf)));
        assertThat(workers.get(new WorkerId("r9-ui-worker")).status()).isEqualTo(WorkerStatus.OFFLINE);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }

    private static String csrf(String html) {
        var matcher = Pattern.compile("name=\\\"_csrf\\\"[^>]*value=\\\"([^\\\"]+)\\\"").matcher(html);
        assertThat(matcher.find()).as("CSRF token in rendered Web Console page").isTrue();
        return matcher.group(1);
    }

    private static String form(Map<String, String> values) {
        return values.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .reduce((a, b) -> a + "&" + b).orElse("");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
