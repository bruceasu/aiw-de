package me.asu.aidev.webconsole.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipFile;
import me.asu.aidev.modelauth.PlaneModelRuntime;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

class DesktopBrowserTest {
    @Test
    void opensOnlyForAnInteractiveLauncherAndHonorsNoBrowser() {
        assertThat(DesktopBrowser.enabled(new MockEnvironment(), new String[0])).isFalse();

        var environment = new StandardEnvironment();
        var environmentVariables = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
        environment.getPropertySources().replace(environmentVariables,
                new SystemEnvironmentPropertySource(environmentVariables, Map.of("AIWDE_DESKTOP_OPEN_BROWSER", "true")));
        assertThat(DesktopBrowser.enabled(environment, new String[0])).isTrue();
        assertThat(DesktopBrowser.enabled(environment, new String[]{"--no-browser"})).isFalse();
    }

    @Test
    void usesThePortAndProtocolOfTheRunningServer() throws Exception {
        assertThat(DesktopBrowser.consoleUrl(InetAddress.getByName("0.0.0.0"), 18080, false, ""))
                .isEqualTo(URI.create("http://127.0.0.1:18080/ui"));
        assertThat(DesktopBrowser.consoleUrl(InetAddress.getByName("::1"), 18443, true, "/plane"))
                .isEqualTo(URI.create("https://[0:0:0:0:0:0:0:1]:18443/plane/ui"));
    }

    @Test
    void bundlesTheSharedLauncherAndBothBrowserAdapters() throws Exception {
        var command = new PlaneModelRuntime("python").desktopCommand("").command();
        assertThat(command.getLast()).isEqualTo("desktop_launcher");
        try (var archive = new ZipFile(command.get(command.size() - 2))) {
            assertThat(archive.getEntry("platform_adapters/desktop_launcher.py")).isNotNull();
            assertThat(archive.getEntry("platform_adapters/desktop_browser.py")).isNotNull();
            assertThat(archive.getEntry("platform_adapters/desktop_webview.py")).isNotNull();
        }
    }

    @Test
    void usesTheDevelopmentLauncherScriptWhenConfigured() {
        var script = Path.of("scripts", "desktop.py");
        var command = new PlaneModelRuntime("python").desktopCommand(script.toString()).command();
        assertThat(command).containsExactly("python", "-I", "-B", "-X", "utf8", script.toAbsolutePath().toString());
    }

    @Test
    void opensTheDesktopAddressWithThePlatformsDefaultBrowser() {
        var url = URI.create("http://127.0.0.1:18080/ui");
        String launcher = Path.of("Windows root", "System32", "rundll32.exe").toString();
        assertThat(DesktopBrowser.systemBrowser("windows 11", Map.of("SystemRoot", "Windows root"), url))
                .containsExactly(launcher, "url.dll,FileProtocolHandler", url.toString());
        assertThat(DesktopBrowser.systemBrowser("mac os x", Map.of(), url)).containsExactly("/usr/bin/open", url.toString());
        assertThat(DesktopBrowser.systemBrowser("linux", Map.of(), url)).containsExactly("xdg-open", url.toString());
    }
}
