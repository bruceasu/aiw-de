package me.asu.aidev.work.application;

import jakarta.servlet.http.HttpSession;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/r1/task-schedules")
public class TaskScheduleController {
    private final TaskSchedules schedules;
    private final WebConsoleSecurityService security;

    public TaskScheduleController(TaskSchedules schedules, WebConsoleSecurityService security) {
        this.schedules = schedules;
        this.security = security;
    }

    @GetMapping
    public TaskSchedules.Page list(@RequestParam(defaultValue = "0") int page, HttpSession session) {
        return schedules.list(actor(session), page);
    }

    @PostMapping
    public TaskSchedules.View create(@RequestBody TaskSchedules.Create input, HttpSession session) {
        return schedules.create(actor(session), input);
    }

    @PostMapping("/{id}/cancel")
    public TaskSchedules.View cancel(@PathVariable UUID id, HttpSession session) {
        return schedules.cancel(actor(session), id);
    }

    private String actor(HttpSession session) {
        security.requireOperator(session);
        return security.actor(session);
    }

    @ExceptionHandler({NoSuchElementException.class, SecurityException.class, IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<Map<String,String>> invalid(RuntimeException error) {
        var status = switch (error) {
            case NoSuchElementException ignored -> HttpStatus.NOT_FOUND;
            case SecurityException ignored -> HttpStatus.FORBIDDEN;
            case IllegalArgumentException ignored -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(Map.of("error", error.getMessage() == null ? status.getReasonPhrase() : error.getMessage()));
    }
}
