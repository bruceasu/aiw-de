package me.asu.aidev.webconsole.application;

import com.pty4j.PtyProcess;
import com.pty4j.PtyProcessBuilder;
import com.pty4j.WinSize;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
public class LocalDesktopTerminals {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final Set<String> ENVIRONMENT = Set.of("PATH", "PATHEXT", "SYSTEMROOT", "SYSTEMDRIVE", "WINDIR",
            "COMSPEC", "PROGRAMFILES", "PROGRAMFILES(X86)", "PROGRAMDATA", "USERPROFILE", "USERNAME", "USER",
            "APPDATA", "LOCALAPPDATA", "HOME", "LANG", "LC_ALL", "JAVA_HOME", "TEMP", "TMP", "TMPDIR");
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final java.util.concurrent.ScheduledExecutorService timer;
    private final boolean enabled;

    private static final class Session {
        final UUID id = UUID.randomUUID();
        final String owner;
        final String profile;
        final Instant started = Instant.now();
        final PtyProcess process;
        volatile SseEmitter stream;

        Session(String owner, String profile, PtyProcess process) {
            this.owner = owner;
            this.profile = profile;
            this.process = process;
        }
    }

    public record Terminal(UUID id, String profile, Instant started) {}

    public LocalDesktopTerminals(@Value("${aiwde.local-desktop.terminal-enabled:false}") boolean enabled) {
        this.enabled = enabled;
        timer = enabled ? Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory()) : null;
        if (timer != null) timer.scheduleWithFixedDelay(this::keepAlive, 10, 10, TimeUnit.SECONDS);
    }

    public boolean enabled() { return enabled; }

    public List<String> profiles() { return List.copyOf(shells().keySet()); }

    public List<Terminal> list(String owner) {
        return sessions.values().stream().filter(s -> s.owner.equals(owner)).map(s -> new Terminal(s.id, s.profile, s.started)).toList();
    }

    public synchronized Terminal open(String owner, String profile, Path workingDirectory, Path program,
                                      List<String> arguments, Path opt, int columns, int rows) throws IOException {
        checkSize(columns, rows);
        if (sessions.size() >= 24 || list(owner).size() >= 8) throw error(HttpStatus.TOO_MANY_REQUESTS, "desktop.error.terminalLimit");
        var command = command(profile, workingDirectory, program, arguments == null ? List.of() : arguments);
        var environment = new LinkedHashMap<String, String>();
        System.getenv().forEach((key, value) -> {
            if (ENVIRONMENT.contains(key.toUpperCase(Locale.ROOT))) environment.put(key, value);
        });
        String pathKey = environment.keySet().stream().filter(key -> key.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
        List<String> search = new ArrayList<>();
        if (!opt.toString().contains(File.pathSeparator)) search.add(opt.toString());
        try (var apps = Files.newDirectoryStream(opt)) {
            for (Path app : apps) {
                if (!Files.isDirectory(app) || !app.toRealPath().startsWith(opt) || app.toString().contains(File.pathSeparator)) continue;
                Path bin = app.resolve("bin");
                search.add(app.toString());
                if (Files.isDirectory(bin) && bin.toRealPath().startsWith(opt)) search.add(bin.toString());
                if (search.size() >= 100) break;
            }
        }
        if (environment.containsKey(pathKey)) search.add(environment.get(pathKey));
        environment.put(pathKey, String.join(File.pathSeparator, search));
        environment.put("TERM", "xterm-256color");
        PtyProcess process = new PtyProcessBuilder(command.toArray(String[]::new)).setEnvironment(environment)
                .setDirectory(workingDirectory.toString()).setInitialColumns(columns).setInitialRows(rows).start();
        var session = new Session(owner, profile, process);
        sessions.put(session.id, session);
        return new Terminal(session.id, profile, session.started);
    }

    public SseEmitter stream(String owner, UUID id) {
        Session session = require(owner, id);
        synchronized (session) {
            if (session.stream != null) throw error(HttpStatus.CONFLICT, "desktop.error.terminalAttached");
            var emitter = new SseEmitter(0L);
            session.stream = emitter;
            emitter.onCompletion(() -> terminate(session));
            emitter.onError(error -> terminate(session));
            Thread.startVirtualThread(() -> read(session, emitter));
            return emitter;
        }
    }

    private void read(Session session, SseEmitter emitter) {
        try (var input = session.process.getInputStream()) {
            byte[] data = new byte[8192];
            for (int read; (read = input.read(data)) != -1;) {
                if (read > 0) emitter.send(SseEmitter.event().name("output").data(Base64.getEncoder().encodeToString(Arrays.copyOf(data, read))));
            }
            emitter.send(SseEmitter.event().name("exit").data("closed"));
        } catch (IOException | IllegalStateException ignored) { /* The stream or PTY has closed. */ }
        finally { terminate(session); }
    }

    public void input(String owner, UUID id, String text) throws IOException {
        if (text == null || text.length() > 16_384) throw error(HttpStatus.BAD_REQUEST, "desktop.error.input");
        Session session = require(owner, id);
        var output = session.process.getOutputStream();
        synchronized (output) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }

    public void resize(String owner, UUID id, int columns, int rows) {
        checkSize(columns, rows);
        require(owner, id).process.setWinSize(new WinSize(columns, rows));
    }

    private static void checkSize(int columns, int rows) {
        if (columns < 2 || columns > 400 || rows < 2 || rows > 200) throw error(HttpStatus.BAD_REQUEST, "desktop.error.terminalSize");
    }

    public void close(String owner, UUID id) { terminate(require(owner, id)); }

    public void closeOwner(String owner) {
        sessions.values().stream().filter(session -> session.owner.equals(owner)).forEach(this::terminate);
    }

    private Session require(String owner, UUID id) {
        Session session = sessions.get(id);
        if (session == null || !session.owner.equals(owner)) throw error(HttpStatus.NOT_FOUND, "desktop.error.terminalMissing");
        return session;
    }

    private void keepAlive() {
        for (Session session : sessions.values()) {
            var stream = session.stream;
            if (stream == null) {
                if (Duration.between(session.started, Instant.now()).toSeconds() >= 20) terminate(session);
            } else {
                try { stream.send(SseEmitter.event().comment("keep-alive")); }
                catch (IOException | IllegalStateException ignored) { terminate(session); }
            }
        }
    }

    private void terminate(Session session) {
        if (!sessions.remove(session.id, session)) return;
        try {
            ProcessHandle.of(session.process.pid()).ifPresent(handle -> handle.descendants().forEach(ProcessHandle::destroyForcibly));
        } catch (UnsupportedOperationException | IllegalStateException ignored) { /* The PTY still owns the foreground process. */ }
        finally {
            session.process.destroyForcibly();
            if (session.stream != null) session.stream.complete();
        }
    }

    @PreDestroy
    void shutdown() {
        if (timer != null) timer.shutdownNow();
        sessions.values().forEach(this::terminate);
    }

    private static Map<String, Path> shells() {
        Map<String, Path> available = new LinkedHashMap<>();
        if (WINDOWS) {
            add(available, "pwsh", executable("pwsh"));
            add(available, "powershell", executable("powershell"));
            add(available, "cmd", executable("cmd"));
            add(available, "wsl", executable("wsl"));
            String programs = System.getenv("ProgramFiles");
            if (programs != null) add(available, "git-bash", Path.of(programs, "Git", "bin", "bash.exe"));
            add(available, "msys2", Path.of("C:/msys64/usr/bin/bash.exe"));
            Path bash = executable("bash");
            if (bash != null && !bash.toString().toLowerCase(Locale.ROOT).contains("\\system32\\")) add(available, "bash", bash);
        } else {
            add(available, "bash", executable("bash"));
            add(available, "sh", executable("sh"));
            add(available, "pwsh", executable("pwsh"));
        }
        return available;
    }

    private static void add(Map<String, Path> profiles, String name, Path executable) {
        if (executable != null && Files.isRegularFile(executable)) profiles.put(name, executable);
    }

    private static Path executable(String name) {
        for (String directory : System.getenv().getOrDefault("PATH", "").split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (directory.isBlank()) continue;
            for (String extension : WINDOWS ? List.of(".exe", ".cmd", ".bat") : List.of("")) {
                Path candidate = Path.of(directory.replace("\"", ""), name + extension);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return candidate;
            }
        }
        return null;
    }

    private static List<String> command(String profile, Path workingDirectory, Path program, List<String> args) {
        var shells = shells();
        String selected = profile == null || profile.isBlank() ? shells.keySet().stream().findFirst().orElse("") : profile;
        if (args.size() > 50 || args.stream().anyMatch(arg -> arg == null || arg.length() > 4096 || arg.indexOf(0) >= 0)) {
            throw error(HttpStatus.BAD_REQUEST, "desktop.error.arguments");
        }
        if (program == null) {
            Path shell = shells.get(selected);
            if (shell == null) throw error(HttpStatus.BAD_REQUEST, "desktop.error.shellMissing");
            return "wsl".equals(selected) ? List.of(shell.toString(), "--cd", workingDirectory.toString()) : List.of(shell.toString());
        }
        String name = program.getFileName().toString();
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        Path runtime;
        List<String> command = new ArrayList<>();
        switch (extension) {
            case "sh" -> {
                String sh = WINDOWS && shells.containsKey(selected) && Set.of("wsl", "git-bash", "msys2", "bash").contains(selected)
                        ? selected : List.of("bash", "git-bash", "msys2", "wsl", "sh").stream().filter(shells::containsKey).findFirst().orElse("");
                runtime = shells.get(sh);
                if ("wsl".equals(sh)) command.addAll(List.of("--cd", workingDirectory.toString(), "--exec", "bash"));
                command.add("./" + name);
            }
            case "ps1" -> {
                runtime = shells.getOrDefault("pwsh", shells.get("powershell"));
                command.addAll(List.of("-File", program.toString()));
            }
            case "bat", "cmd" -> { runtime = program; }
            case "py" -> { runtime = executable("python"); command.add(program.toString()); }
            case "js", "mjs", "cjs" -> { runtime = executable("node"); command.add(program.toString()); }
            case "java" -> { runtime = executable("ajava"); command.add(program.toString()); }
            default -> throw error(HttpStatus.BAD_REQUEST, "desktop.error.programType");
        }
        if (runtime == null) throw error(HttpStatus.BAD_REQUEST, "desktop.error.runtimeMissing");
        command.addFirst(runtime.toString());
        command.addAll(args);
        if (runtime.toString().toLowerCase(Locale.ROOT).matches(".*\\.(bat|cmd)$")) {
            Path cmd = shells.get("cmd");
            if (cmd == null) throw error(HttpStatus.BAD_REQUEST, "desktop.error.runtimeMissing");
            if (command.stream().anyMatch(arg -> arg.chars().anyMatch(c -> c < 32 || "%!\"&|<>^()".indexOf(c) >= 0))) {
                throw error(HttpStatus.BAD_REQUEST, "desktop.error.arguments");
            }
            command.addAll(0, List.of(cmd.toString(), "/D", "/V:OFF", "/C", "call"));
        }
        return command;
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
