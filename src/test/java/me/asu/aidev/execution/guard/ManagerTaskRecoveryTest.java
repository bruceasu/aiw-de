package me.asu.aidev.execution.guard;

import java.nio.file.Files;
import java.nio.file.Path;
import me.asu.aidev.authority.AuthorityRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ManagerTaskRecoveryTest {
    @TempDir Path directory;
    private final ManagerTaskRecovery manager = new ManagerTaskRecovery(new AuthorityRepository(null),
            null, null, null, null, null, null);
    private static final String REF = "a".repeat(32) + "/events.jsonl";
    private static final String EVIDENCE = """
            {"taskId":"task","attemptId":"attempt","event":"guard-start","operation":"model","tool":"MODEL"}
            {"taskId":"task","attemptId":"attempt","event":"context-projected"}
            {"taskId":"task","attemptId":"attempt","event":"resource-terminal","status":"confirmed","runtime":"codex-app-server"}
            {"taskId":"task","attemptId":"attempt","event":"attempt-failed","phase":"MODEL_ERROR","code":"ATTEMPT_CANCELLED"}
            {"taskId":"task","attemptId":"attempt","event":"attempt-cancelled","reason":"deadline"}
            {"taskId":"task","attemptId":"attempt","event":"resource-terminal","status":"unknown","code":"WORKSPACE_PRESERVED"}
            """;

    @Test void verifiesTheExactLocalModelStop() throws Exception {
        Path root = evidence(EVIDENCE);
        var stop = manager.confirmedStop(root, REF, "task", "attempt", "model");
        assertThat(stop).isEqualTo(new GuardContract.StopEvidence("attempt", REF, AuthorityRepository.hash(EVIDENCE), true));
        assertThat(manager.confirmedStop(root, REF, "task", "attempt", "different-model")).isNull();
        assertThat(manager.confirmedStop(root, REF, "task", "different-attempt", "model")).isNull();
        assertThat(manager.confirmedStop(root, "../" + REF, "task", "attempt", "model")).isNull();
    }

    @Test void leavesTheAttemptOpenWhenTheProcessStopIsNotConfirmed() throws Exception {
        Path root = evidence(EVIDENCE.replace("\"confirmed\"", "\"unknown\""));
        assertThat(manager.confirmedStop(root, REF, "task", "attempt", "model")).isNull();
    }

    private Path evidence(String log) throws Exception {
        Path events = directory.resolve(REF);
        Files.createDirectory(events.getParent());
        Files.writeString(events, log);
        Files.writeString(events.resolveSibling("owner.json"), """
                {"owner":"aiw.worker.attempt.v1","taskId":"task","attemptId":"attempt"}
                """);
        return directory.toRealPath();
    }
}
