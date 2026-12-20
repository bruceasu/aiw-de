package me.asu.aidev.approval.telegram;

import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Map;
import me.asu.aidev.webconsole.security.WebConsoleSecurityService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;

@RestController
public class TelegramAccountController {
    public record Configure(boolean enabled,String token) {}
    public record Verification(String code) {}

    private final TelegramAccount accounts;
    private final WebConsoleSecurityService security;
    private final TelegramSettings settings;

    public TelegramAccountController(TelegramAccount accounts,WebConsoleSecurityService security,TelegramSettings settings) {
        this.accounts=accounts;
        this.security=security;
        this.settings=settings;
    }

    @GetMapping("/ui/telegram")
    public ModelAndView page(HttpSession session) {
        security.requireOperator(session);
        return new ModelAndView("ui/telegram",Map.of("canManageTelegram",security.explicitlySignedIn(session)));
    }

    @GetMapping("/api/telegram")
    public ResponseEntity<?> status(HttpSession session) {
        return response(accounts.status(actor(session)));
    }

    @PostMapping("/api/telegram/settings")
    public synchronized ResponseEntity<?> configure(HttpSession session,@RequestBody Configure input) {
        String actor=actor(session),token=input.token()==null?null:input.token().strip();
        try {
            if(token!=null && !token.isBlank())settings.validateToken(token);
            settings.save(input.enabled(),token);
            settings.load();
            return response(accounts.status(actor));
        } catch(IOException unavailable) {
            return ResponseEntity.status(502).body(Map.of("error","Telegram could not verify the Bot token."));
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(503).body(Map.of("error","Telegram settings were not saved."));
        }
    }

    @PostMapping("/api/telegram/link")
    public ResponseEntity<?> link(HttpSession session) {
        String actor=actor(session);
        var bot=settings.state().active();
        if(bot==null || !bot.accounts())return ResponseEntity.status(503).body(Map.of("error","Telegram is disabled."));
        String nonce=accounts.issue(actor,session.getId());
        String url="";
        try {
            String username=bot.client().username();
            if(username.matches("[A-Za-z0-9_]{5,32}"))url="https://t.me/"+username+"?start="+nonce;
        } catch(IOException ignored) {
            // The start command remains available if Telegram does not return the bot name.
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return response(Map.of("command","/link "+nonce,"url",url));
    }

    @PostMapping("/api/telegram/verify")
    public ResponseEntity<?> verify(HttpSession session,@RequestBody Verification input) {
        String actor=actor(session);
        if(!accounts.verify(actor,session.getId(),input.code()))
            return ResponseEntity.badRequest().body(Map.of("error","Invalid or expired code. Generate a new link after five attempts."));
        return response(accounts.status(actor));
    }

    @PostMapping("/api/telegram/unlink")
    public ResponseEntity<?> unlink(HttpSession session) {
        String actor=actor(session);
        accounts.unlink(actor);
        return response(accounts.status(actor));
    }

    private String actor(HttpSession session) {
        security.requireOperator(session);
        if(!security.explicitlySignedIn(session))throw new SecurityException("Sign in to the Plane administrator account first.");
        return security.actor(session);
    }

    private ResponseEntity<?> response(Object value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<?> denied(SecurityException error) {
        return ResponseEntity.status(403).body(Map.of("error",error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("error",error.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<?> conflict(IllegalStateException error) {
        String message=error.getMessage();
        if(message!=null && message.startsWith("MODEL_"))message="Plane credential storage is unavailable. Check the credential vault.";
        return ResponseEntity.status(409).body(Map.of("error",message==null?"Telegram settings are unavailable.":message));
    }
}
