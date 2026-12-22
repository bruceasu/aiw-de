package me.asu.aidev.webconsole.application;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import me.asu.aidev.modelauth.PlaneModelRuntime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class DesktopBrowser {
    private static final Logger log = LoggerFactory.getLogger(DesktopBrowser.class);
    private static final String LAUNCHED = "aiwde.desktop.browser.launched";
    private final PlaneModelRuntime runtime;

    public DesktopBrowser(PlaneModelRuntime runtime) {
        this.runtime = runtime;
    }

    @EventListener
    void open(ApplicationReadyEvent event) {
        if (!(event.getApplicationContext() instanceof WebServerApplicationContext context)) return;
        var config = event.getApplicationContext().getEnvironment();
        try {
            if (!enabled(config, event.getArgs()) || Boolean.getBoolean(LAUNCHED)) return;
            var address = InetAddress.getByName(config.getProperty("server.address", "127.0.0.1"));
            var url = consoleUrl(address, context.getWebServer().getPort(),
                    config.getProperty("server.ssl.enabled", Boolean.class, false),
                    config.getProperty("server.servlet.context-path", ""));
            var os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            var environment = System.getenv();
            if (!hasDesktop(os, environment)) {
                log.info("Plane is ready at {}. No graphical desktop detected.", url);
                return;
            }
            // DevTools publishes ready events again when the application classloader restarts.
            System.setProperty(LAUNCHED, "true");
            launch(url, config.getProperty("aiwde.desktop.launcher-script", ""), os, environment);
        } catch (IOException | URISyntaxException | RuntimeException error) {
            log.warn("Plane is running. Could not open the desktop browser: {}", error.getMessage());
        }
    }

    private void launch(URI url, String script, String os, Map<String, String> env) throws IOException {
        try {
            var launcher = runtime.desktopCommand(script);
            launcher.command().addAll(List.of("--open-only", url.toString()));
            launcher.inheritIO().start();
        } catch (IOException | IllegalStateException error) {
            log.warn("The desktop launcher could not start. Opening {} in the system browser. Cause: {}", url, error.getMessage());
            new ProcessBuilder(systemBrowser(os, env, url)).start();
        }
    }

    static List<String> systemBrowser(String os, Map<String, String> env, URI url) {
        if (os.startsWith("windows")) {
            var launcher = Path.of(env.getOrDefault("SystemRoot", "C:\\Windows"), "System32", "rundll32.exe");
            return List.of(launcher.toString(), "url.dll,FileProtocolHandler", url.toString());
        }
        return List.of(os.startsWith("mac") ? "/usr/bin/open" : "xdg-open", url.toString());
    }

    static boolean enabled(Environment config, String[] args) {
        return !Arrays.asList(args).contains("--no-browser")
                && config.getProperty("aiwde.desktop.open.browser", Boolean.class, false);
    }

    static URI consoleUrl(InetAddress address, int port, boolean tls, String contextPath) throws URISyntaxException {
        String host = address == null || address.isAnyLocalAddress()
                ? (address instanceof Inet6Address ? "::1" : "127.0.0.1") : address.getHostAddress();
        return new URI(tls ? "https" : "http", null, host, port, contextPath + "/ui", null, null);
    }

    private static boolean hasDesktop(String os, Map<String, String> env) {
        if (os.startsWith("windows")) return !"Services".equalsIgnoreCase(env.get("SESSIONNAME"));
        if (os.startsWith("mac")) return true;
        return !env.getOrDefault("DISPLAY", "").isBlank() || !env.getOrDefault("WAYLAND_DISPLAY", "").isBlank();
    }
}
