package me.asu.aidev.modelauth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Only application code is unpacked. Credentials and prompts never enter the archive. */
@Component
public final class PlaneModelRuntime {
    private static final List<String> FILES = List.of(
            "__main__.py", "platform_adapters/__init__.py", "platform_adapters/manager_model.py",
            "platform_adapters/desktop_launcher.py", "platform_adapters/desktop_browser.py", "platform_adapters/desktop_webview.py",
            "platform_adapters/model_runtime.py", "platform_adapters/model_catalog.py",
            "platform_adapters/model_auth_protocol.py", "platform_adapters/oauth_primitives.py",
            "platform_adapters/private_config.py", "aiw_model/__init__.py", "aiw_model/codex.py",
            "aiw_model/images.py", "aiw_model/support.py", "aiw_model/windows_process.py");
    private final String python;
    private Path archive;

    public PlaneModelRuntime(@Value("${aiwde.plane-runtime.python:}") String python) {
        this.python = python.isBlank() ?
                (System.getProperty("os.name").startsWith("Windows") ? "python" : "python3") : python;
    }

    public ProcessBuilder command(String module) {
        return new ProcessBuilder(python, "-I", "-B", "-X", "utf8", archive().toString(), module)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
    }

    public ProcessBuilder desktopCommand(String script) {
        if (script.isBlank()) return command("desktop_launcher");
        return new ProcessBuilder(python, "-I", "-B", "-X", "utf8", Path.of(script).toAbsolutePath().normalize().toString());
    }

    private synchronized Path archive() {
        if (archive != null && Files.isRegularFile(archive)) return archive;
        try {
            Path file = Files.createTempFile("aiw-plane-", ".pyz");
            file.toFile().deleteOnExit();
            try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                for (String name : FILES) {
                    try (var source = new ClassPathResource("plane-runtime/" + name).getInputStream()) {
                        zip.putNextEntry(new ZipEntry(name));
                        source.transferTo(zip);
                        zip.closeEntry();
                    }
                }
            }
            archive = file;
            return file;
        } catch (IOException error) {
            throw new IllegalStateException("PLANE_MODEL_RUNTIME_UNAVAILABLE", error);
        }
    }
}
