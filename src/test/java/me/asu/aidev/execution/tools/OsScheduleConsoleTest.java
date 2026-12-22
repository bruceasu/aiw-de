package me.asu.aidev.execution.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

class OsScheduleConsoleTest {
    @TempDir Path scratch;
    private final WebConsoleSecurityService security = new WebConsoleSecurityService("admin", "fixture");

    @Test
    void discoversTheVirtualScriptsFolderWithoutRestarting() throws Exception {
        Path root = scratch.resolve("plane");
        var console = console("", root.toString());
        var session = new MockHttpSession();
        security.login(session);

        var unavailable = console.list(session);
        assertEquals(false, unavailable.get("enabled"));
        assertEquals("/opt/aiw-de/schedules", unavailable.get("virtualDirectory"));

        Path scripts = Files.createDirectories(root.resolve("opt/aiw-de/schedules"));
        assertEquals(scripts.toRealPath(), console.scriptDirectory());
    }

    @Test
    void retainsTheExplicitPathAndRejectsAFileAsTheDefaultDirectory() throws Exception {
        Path root = Files.createDirectory(scratch.resolve("plane"));
        Path explicit = Files.createDirectory(scratch.resolve("existing-scripts"));
        Path parent = Files.createDirectories(root.resolve("opt/aiw-de"));
        Files.createFile(parent.resolve("schedules"));

        assertEquals(explicit, console(explicit.toString(), root.toString()).scriptDirectory());
        assertNull(console("", "").scriptDirectory());
        var error = assertThrows(ResponseStatusException.class, () -> console("", root.toString()).scriptDirectory());
        assertEquals("schedules.error.virtualDirectory", error.getReason());
    }

    private OsScheduleConsole console(String directory, String virtualRoot) {
        return new OsScheduleConsole(security, directory, "", "unused-adapter.py", virtualRoot);
    }
}
