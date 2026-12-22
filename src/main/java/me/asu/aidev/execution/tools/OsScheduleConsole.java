package me.asu.aidev.execution.tools;

import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class OsScheduleConsole {
    private static final String API = "/api/r1/tools/os-schedules";
    private static final String VIRTUAL_SCRIPTS = "/opt/aiw-de/schedules";
    private final WebConsoleSecurityService security;
    private final String directory, python;
    private final Path virtualRoot;
    private final Path adapter;
    private final boolean windows = System.getProperty("os.name").startsWith("Windows");

    public OsScheduleConsole(WebConsoleSecurityService security,
            @Value("${aiwde.os-schedule.script-directory:}") String directory,
            @Value("${aiwde.os-schedule.python:}") String python,
            @Value("${aiwde.os-schedule.adapter:scripts/os-schedule/manage.py}") String adapter,
            @Value("${aiwde.local-desktop.root:}") String virtualRoot) {
        this.security = security;
        this.directory = directory;
        this.python = python.isBlank() ? (windows ? "python" : "python3") : python;
        this.adapter = Path.of(adapter).toAbsolutePath();
        this.virtualRoot = virtualRoot.isBlank() ? null : Path.of(virtualRoot).toAbsolutePath().normalize();
    }

    public record Edit(String name, String script, String frequency, String time) {}

    Path scriptDirectory() throws IOException {
        if (!directory.isBlank()) return Path.of(directory).toAbsolutePath();
        if (virtualRoot == null) return null;
        Path candidate = virtualRoot.resolve(VIRTUAL_SCRIPTS.substring(1));
        if (Files.notExists(candidate, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "schedules.error.virtualDirectory");
        }
        Path actual = candidate.toRealPath();
        if (!actual.startsWith(virtualRoot.toRealPath())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "schedules.error.virtualDirectory");
        }
        return actual;
    }

    private List<String> scripts(Path scriptDirectory) throws IOException {
        if (scriptDirectory == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "尚未配置服务器脚本目录");
        try (var paths = Files.list(scriptDirectory)) {
            return paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> windows || Files.isExecutable(p))
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.matches(windows ? "(?i)[a-z0-9_-]+\\.(exe|cmd|bat)" : "[A-Za-z0-9_-]+\\.sh"))
                    .sorted().toList();
        }
    }

    @GetMapping("/ui/schedules")
    public String page(HttpSession session) {
        security.requireOperator(session);
        return "ui/schedules";
    }

    @GetMapping(API) @ResponseBody
    public Map<String,Object> list(HttpSession session) throws IOException, InterruptedException {
        security.requireOperator(session);
        Path scriptDirectory = scriptDirectory();
        var result = new LinkedHashMap<String,Object>();
        result.put("enabled", scriptDirectory != null);
        if (directory.isBlank() && virtualRoot != null) result.put("virtualDirectory", VIRTUAL_SCRIPTS);
        if (scriptDirectory != null) {
            result.put("scripts", scripts(scriptDirectory));
            result.put("tasks", invoke("list"));
        }
        return result;
    }

    @PostMapping(API) @ResponseBody
    public Map<String,String> create(HttpSession session, @RequestBody Edit edit) throws IOException, InterruptedException {
        security.requireOperator(session);
        Path scriptDirectory = scriptDirectory();
        if (edit.script() == null || !scripts(scriptDirectory).contains(edit.script()) || edit.name() == null ||
                !edit.name().matches("[a-z][a-z0-9-]{0,39}") || edit.time() == null ||
                !edit.time().matches(("once".equals(edit.frequency()) ? "[0-9]{4}-[0-9]{2}-[0-9]{2}T" : "") + "(?:[01][0-9]|2[0-3]):[0-5][0-9]") ||
                !List.of("once","day","workday","weekend").contains(Objects.toString(edit.frequency(),""))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务名称、脚本或时间规则无效");
        }
        return Map.of("result", invoke("create", edit.name(), edit.frequency(), edit.time(),
                scriptDirectory.resolve(edit.script()).toString()));
    }

    @PostMapping(API + "/{name}/delete") @ResponseBody
    public Map<String,String> delete(HttpSession session, @PathVariable String name) throws IOException, InterruptedException {
        security.requireOperator(session);
        if (scriptDirectory() == null || !name.matches("[a-z][a-z0-9-]{0,39}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "系统任务未启用或名称无效");
        return Map.of("result", invoke("delete", name));
    }

    private String invoke(String... args) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of(python, "-X", "utf8", adapter.toString()));
        command.addAll(Arrays.asList(args));
        var builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("PYTHONIOENCODING","utf-8");
        var process = builder.start();
        try {
            process.getOutputStream().close();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (process.waitFor() != 0) throw new ResponseStatusException(HttpStatus.CONFLICT, output);
            return output;
        } finally {
            process.destroy();
        }
    }
}
