package me.asu.aidev.webconsole.protocol.http;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import me.asu.aidev.webconsole.application.LocalDesktopFiles;
import me.asu.aidev.webconsole.application.LocalDesktopTerminals;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/r1/local-desktop")
public class LocalDesktopController {
    private static final String TERMINAL_SESSION = "aiw.desktop.terminals";
    private final WebConsoleSecurityService security;
    private final LocalDesktopFiles files;
    private final LocalDesktopTerminals terminals;

    public LocalDesktopController(WebConsoleSecurityService security, LocalDesktopFiles files, LocalDesktopTerminals terminals) {
        this.security = security;
        this.files = files;
        this.terminals = terminals;
    }

    public record Change(String action, String source, String target) {}
    public record Start(String profile, String directory, String program, List<String> arguments, int columns, int rows) {}
    public record Input(String text) {}
    public record Size(int columns, int rows) {}
    public record Save(String path, String version, String text) {}
    public record CreateText(String path, String text) {}

    private HttpSession access(HttpServletRequest request, boolean terminal) {
        HttpSession session = request.getSession(false);
        String from = request.getHeader("Sec-Fetch-Site");
        if (!files.enabled() || !security.localRequest(request) || !security.role(session).canAdmin()
                || from != null && !Set.of("same-origin", "none").contains(from)
                || terminal && !terminals.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "desktop.error.unavailable");
        }
        return session;
    }

    @GetMapping("/files")
    public List<LocalDesktopFiles.Entry> list(HttpServletRequest request, @RequestParam(defaultValue = "/") String path) throws IOException {
        files.prepare(security.username(access(request, false)));
        return files.list(path);
    }

    @GetMapping("/download")
    public ResponseEntity<?> download(HttpServletRequest request, @RequestParam String path) throws IOException {
        HttpSession session = access(request, false);
        files.prepare(security.username(session));
        if ("/proc/terminals.json".equals(path)) {
            return attachment("terminals.json", MediaType.APPLICATION_JSON).body(Map.of("terminals", terminals.list(session.getId())));
        }
        Path file = files.file(path);
        return attachment(file.getFileName().toString(), MediaType.APPLICATION_OCTET_STREAM).body(new FileSystemResource(file));
    }

    private ResponseEntity.BodyBuilder attachment(String name, MediaType type) {
        return ResponseEntity.ok().contentType(type).header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString());
    }

    @PostMapping("/files/change")
    public ResponseEntity<Void> change(HttpServletRequest request, @RequestBody Change change) throws IOException {
        files.prepare(security.username(access(request, false)));
        if (change.action() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "desktop.error.operation");
        files.change(change.action(), change.source(), change.target());
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/files/upload", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<Void> upload(HttpServletRequest request, @RequestParam String path) throws IOException {
        files.prepare(security.username(access(request, false)));
        files.upload(path, request.getInputStream());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/files/text")
    public ResponseEntity<LocalDesktopFiles.TextFile> text(HttpServletRequest request, @RequestParam String path) throws IOException {
        files.prepare(security.username(access(request, false)));
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(files.readText(path));
    }

    @PostMapping("/files/text")
    public LocalDesktopFiles.TextFile save(HttpServletRequest request, @RequestBody Save save) throws IOException {
        files.prepare(security.username(access(request, false)));
        return files.saveText(save.path(), save.version(), save.text());
    }

    @PostMapping("/files/text/new")
    public LocalDesktopFiles.TextFile createText(HttpServletRequest request, @RequestBody CreateText create) throws IOException {
        files.prepare(security.username(access(request, false)));
        return files.createText(create.path(), create.text());
    }

    @GetMapping("/terminals/profiles")
    public List<String> profiles(HttpServletRequest request) {
        access(request, true);
        return terminals.profiles();
    }

    @PostMapping("/terminals")
    public LocalDesktopTerminals.Terminal open(HttpServletRequest request, @RequestBody Start start) throws IOException {
        HttpSession session = access(request, true);
        files.prepare(security.username(session));
        String owner = session.getId();
        synchronized (session) {
            if (session.getAttribute(TERMINAL_SESSION) == null) session.setAttribute(TERMINAL_SESSION, new HttpSessionBindingListener() {
                @Override public void valueUnbound(HttpSessionBindingEvent event) { terminals.closeOwner(owner); }
            });
        }
        Path program = start.program() == null ? null : files.file(start.program());
        Path working = program == null ? files.directory(start.directory()) : program.getParent();
        return terminals.open(owner, start.profile(), working, program, start.arguments(), files.directory("/opt"), start.columns(), start.rows());
    }

    @GetMapping(value = "/terminals/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletRequest request, @PathVariable UUID id) {
        return terminals.stream(access(request, true).getId(), id);
    }

    @PostMapping("/terminals/{id}/input")
    public ResponseEntity<Void> input(HttpServletRequest request, @PathVariable UUID id, @RequestBody Input input) throws IOException {
        terminals.input(access(request, true).getId(), id, input.text());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/terminals/{id}/size")
    public ResponseEntity<Void> resize(HttpServletRequest request, @PathVariable UUID id, @RequestBody Size size) {
        terminals.resize(access(request, true).getId(), id, size.columns(), size.rows());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/terminals/{id}")
    public ResponseEntity<Void> close(HttpServletRequest request, @PathVariable UUID id) {
        terminals.close(access(request, true).getId(), id);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> invalid(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Map<String, String>> fileError(IOException error) {
        if (error instanceof FileAlreadyExistsException) return error(HttpStatus.CONFLICT, "desktop.error.exists");
        if (error instanceof DirectoryNotEmptyException) return error(HttpStatus.CONFLICT, "desktop.error.notEmpty");
        if (error instanceof NoSuchFileException) return error(HttpStatus.NOT_FOUND, "desktop.error.fileMissing");
        if (error instanceof java.nio.file.AccessDeniedException) return error(HttpStatus.FORBIDDEN, "desktop.error.denied");
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "desktop.error.io");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }
}
