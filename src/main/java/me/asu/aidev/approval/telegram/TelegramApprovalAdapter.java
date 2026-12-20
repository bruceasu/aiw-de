package me.asu.aidev.approval.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import me.asu.aidev.approval.application.ApprovalService;
import me.asu.aidev.approval.application.DecideApprovalCommand;
import me.asu.aidev.approval.domain.ApprovalChannel;
import me.asu.aidev.approval.domain.ApprovalDecision;
import me.asu.aidev.approval.domain.ApprovalRequest;
import me.asu.aidev.approval.domain.ApprovalRequestId;
import me.asu.aidev.approval.port.ApprovalNotificationPort;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Telegram approval transport using Bot API long polling and inline buttons.
 * Telegram expresses a human decision; ApprovalService remains the authority.
 */
@Component
@ConditionalOnProperty(name = "aiwde.approval.telegram.enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnExpression("'${aiwde.approval.telegram.allowed-user-ids:}'.trim().length() > 0")
public class TelegramApprovalAdapter implements ApprovalNotificationPort {
    public void handleRecordedCallback(TelegramBotApiClient client,String raw) {
        try {handleCallback(client,new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw));}
        catch(java.io.IOException error) {throw new IllegalArgumentException("Invalid recorded approval callback");}
    }
    private static final Logger LOG = Logger.getLogger(TelegramApprovalAdapter.class.getName());
    private static final String APPROVE_PREFIX = "aiw:a:";
    private static final String REJECT_PREFIX = "aiw:r:";

    private final ObjectProvider<ApprovalService> approvalService;
    private final TelegramSettings settings;
    private final String defaultChatId;
    private final Set<Long> allowedUserIds;
    public TelegramApprovalAdapter(
            ObjectProvider<ApprovalService> approvalService,TelegramSettings settings,
            @Value("${aiwde.approval.telegram.default-chat-id:}") String defaultChatId,
            @Value("${aiwde.approval.telegram.allowed-user-ids:}") String allowedUserIds) {
        this.allowedUserIds=parseUserIds(allowedUserIds);
        this.approvalService=approvalService;
        this.settings=settings;
        this.defaultChatId=normalize(defaultChatId);
    }

    @Override
    public boolean supports(ApprovalRequest request) {
        return request.channel()==ApprovalChannel.TELEGRAM && settings.state().active()!=null;
    }

    @Override
    public void approvalRequested(ApprovalRequest request) {
        String chatId = resolveChatId(request.channelRef())
                .orElseThrow(() -> new IllegalStateException(
                        "Telegram approval requires channelRef=chat:<id> or AIW_TELEGRAM_CHAT_ID"));
        String text = "AIW approval required\n"
                + "Approval: " + request.id().value() + "\n"
                + "Subject: " + request.subjectType() + "/" + request.subjectId() + "\n"
                + "Source task: " + request.sourceTaskId().value() + "\n"
                + "Result revision: " + request.resultRevision() + "\n"
                + "Requested by: " + request.requestedBy();
        var bot=settings.state().active();
        if(bot==null)return;
        try {
            bot.client().sendApprovalMessage(chatId, text, request.id().value());
        } catch (IOException e) {
            throw new IllegalStateException("failed to send Telegram approval message", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Telegram approval notification interrupted", e);
        }
    }

    private void handleCallback(TelegramBotApiClient telegram,JsonNode callback) {
        String callbackId = callback.path("id").asText("");
        long userId = callback.path("from").path("id").asLong(Long.MIN_VALUE);
        String data = callback.path("data").asText("");
        JsonNode message = callback.path("message");
        String chatId = message.path("chat").path("id").isNumber()
                ? message.path("chat").path("id").asText()
                : null;
        long messageId = message.path("message_id").asLong(-1);

        if (!allowedUserIds.contains(userId)) {
            answerQuietly(telegram,callbackId, "You are not authorized to approve AIW tasks.", true);
            return;
        }

        ParsedDecision parsed = parseDecision(data).orElse(null);
        if (parsed == null) {
            answerQuietly(telegram,callbackId, "Invalid or expired AIW approval action.", true);
            return;
        }

        ApprovalService service = approvalService.getObject();
        ApprovalRequest request = service.find(parsed.approvalRequestId()).orElse(null);
        if (request == null || request.channel() != ApprovalChannel.TELEGRAM) {
            answerQuietly(telegram,callbackId, "Approval request not found.", true);
            return;
        }
        if (!chatMatches(request, chatId)) {
            answerQuietly(telegram,callbackId, "This approval belongs to another Telegram chat.", true);
            return;
        }

        String actor = "telegram:user:" + userId;
        String note = parsed.decision() == ApprovalDecision.APPROVE
                ? "Approved from Telegram inline button"
                : "Rejected from Telegram inline button";
        try {
            ApprovalRequest decided = service.decide(new DecideApprovalCommand(
                    parsed.approvalRequestId(), parsed.decision(), actor, note));
            String confirmation = decided.status().name().equals("APPROVED") ? "Approved." : "Rejected.";
            answerQuietly(telegram,callbackId, confirmation, false);
            if (chatId != null && messageId >= 0) clearKeyboardQuietly(telegram,chatId, messageId);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Telegram approval decision failed", e);
            answerQuietly(telegram,callbackId, "Decision was not accepted: " + safeMessage(e), true);
        }
    }

    private boolean chatMatches(ApprovalRequest request, String actualChatId) {
        Optional<String> expected = resolveChatId(request.channelRef());
        if (expected.isEmpty() || actualChatId == null) return true;
        String value = expected.get();
        if (value.startsWith("@")) return true;
        return value.equals(actualChatId);
    }

    private void answerQuietly(TelegramBotApiClient telegram,String callbackId, String text, boolean alert) {
        if (callbackId == null || callbackId.isBlank()) return;
        try {
            telegram.answerCallbackQuery(callbackId, text, alert);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "failed to answer Telegram callback query", e);
        }
    }

    private void clearKeyboardQuietly(TelegramBotApiClient telegram,String chatId, long messageId) {
        try {
            telegram.clearInlineKeyboard(chatId, messageId);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "failed to clear Telegram approval buttons", e);
        }
    }

    private Optional<String> resolveChatId(String channelRef) {
        String ref = normalize(channelRef);
        if (ref != null) {
            if (ref.startsWith("chat:")) return Optional.of(ref.substring("chat:".length()).strip());
            return Optional.of(ref);
        }
        return Optional.ofNullable(defaultChatId);
    }

    private static Optional<ParsedDecision> parseDecision(String data) {
        if (data.startsWith(APPROVE_PREFIX)) {
            return id(data.substring(APPROVE_PREFIX.length()), ApprovalDecision.APPROVE);
        }
        if (data.startsWith(REJECT_PREFIX)) {
            return id(data.substring(REJECT_PREFIX.length()), ApprovalDecision.REJECT);
        }
        return Optional.empty();
    }

    private static Optional<ParsedDecision> id(String raw, ApprovalDecision decision) {
        String id = raw == null ? "" : raw.strip();
        if (!id.startsWith("APR-") || id.length() > 50) return Optional.empty();
        try {
            return Optional.of(new ParsedDecision(new ApprovalRequestId(id), decision));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }



    private static Set<Long> parseUserIds(String raw) {
        Set<Long> out = new HashSet<>();
        if (raw == null || raw.isBlank()) return out;
        Arrays.stream(raw.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .forEach(s -> out.add(Long.parseLong(s)));
        return Set.copyOf(out);
    }

    private static String normalize(String value) {
        if (value == null) return null;
        String v = value.strip();
        return v.isEmpty() ? null : v;
    }

    private static String safeMessage(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private record ParsedDecision(ApprovalRequestId approvalRequestId, ApprovalDecision decision) {}
}
