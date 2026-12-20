package com.ibdev.bot.zara.admin;

import com.ibdev.bot.zara.config.ZaraProperties;
import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.request.BaseRequest;
import com.pengrad.telegrambot.request.SendDocument;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.response.BaseResponse;
import jakarta.annotation.PreDestroy;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The operator's own Telegram bot ({@code telegram.admin-token}), separate from the user bot: it
 * carries the admin console and every alert, notice and digest, and talks only to
 * {@code zara.admin-chat-id}.
 * <p>
 * Deliberately a wrapper and not a second {@link TelegramBot} bean: the context keeps exactly one bean
 * of that type (the user bot), so injection by type can never hand operator traffic to the user bot
 * or the other way round.
 * <p>
 * Optional. It is enabled only with its own token, a non-zero admin chat and a token different from
 * the user bot's (two pollers on one token make Telegram reject one of them with 409, and the user
 * bot would start losing updates). Disabled, every operation is a silent no-op and alerts stay
 * log-only, exactly as without an admin chat before the split.
 */
@Log4j2
@Component
public class AdminBot {

    private final TelegramBot bot;
    private final Long adminChatId;

    @Autowired
    public AdminBot(
            @Value("${telegram.admin-token:}") final String adminToken,
            @Value("${telegram.token}") final String userToken,
            final ZaraProperties properties) {
        this(createBot(adminToken, userToken, properties.getAdminChatId()), properties.getAdminChatId());
    }

    /**
     * Explicit wiring, used by tests: {@code bot == null} stands for "no admin token".
     */
    public AdminBot(final TelegramBot bot, final Long adminChatId) {
        this.bot = bot;
        this.adminChatId = adminChatId;
    }

    /**
     * Creates the admin bot only when it will be enabled, logging the one reason it is not.
     */
    private static TelegramBot createBot(final String adminToken, final String userToken, final Long adminChatId) {
        if (adminToken == null || adminToken.isBlank()) {
            log.warn("Admin bot disabled: telegram.admin-token (ZARA_ADMIN_BOT_TOKEN) is not set; operator alerts go to the log only.");
            return null;
        }
        if (adminToken.equals(userToken)) {
            log.warn("Admin bot disabled: ZARA_ADMIN_BOT_TOKEN equals the user bot token; give the admin bot its own token.");
            return null;
        }
        if (adminChatId == null || adminChatId == 0) {
            log.warn("Admin bot disabled: zara.admin-chat-id (ZARA_ADMIN_CHAT_ID) is not set; operator alerts go to the log only.");
            return null;
        }
        return new TelegramBot(adminToken);
    }

    public boolean isEnabled() {
        return this.bot != null && this.adminChatId != null && this.adminChatId != 0;
    }

    public Long adminChatId() {
        return this.adminChatId;
    }

    public boolean isAdmin(final long chatId) {
        return isEnabled() && chatId == this.adminChatId;
    }

    /**
     * Sends a message to the admin chat; throws when Telegram rejects it, so the caller logs the
     * failure instead of losing the alert silently.
     */
    public void sendText(final String text) {
        if (isEnabled()) {
            requireOk(this.bot.execute(new SendMessage(this.adminChatId, text)));
        }
    }

    /**
     * Sends a text file to the admin chat; throws when Telegram rejects it, like {@link #sendText}.
     */
    public void sendDocument(final byte[] body, final String fileName, final String caption) {
        if (isEnabled()) {
            requireOk(this.bot.execute(new SendDocument(this.adminChatId, body)
                    .fileName(fileName)
                    .contentType("text/plain")
                    .caption(caption)));
        }
    }

    /**
     * pengrad reports a rejected request as {@code ok=false} rather than an exception. The usual cause
     * with a fresh admin bot is 403 "bot can't initiate conversation": a bot cannot write first, so the
     * operator has to press /start in it once. A {@code null} response (never returned by pengrad
     * itself) counts as delivered.
     */
    private static void requireOk(final BaseResponse response) {
        if (response == null || response.isOk()) {
            return;
        }
        final var hint = response.errorCode() == 403
                ? " (press /start in the admin bot once from zara.admin-chat-id)"
                : "";
        throw new IllegalStateException("Telegram rejected the admin bot request: "
                + response.errorCode() + " " + response.description() + hint);
    }

    /**
     * Any request on the admin bot (the console edits messages and answers callbacks); {@code null}
     * when disabled.
     */
    public <T extends BaseRequest<T, R>, R extends BaseResponse> R execute(final BaseRequest<T, R> request) {
        return isEnabled() ? this.bot.execute(request) : null;
    }

    public void setUpdatesListener(final UpdatesListener listener) {
        if (isEnabled()) {
            this.bot.setUpdatesListener(listener);
        }
    }

    /**
     * Stops polling on context close. Runs after {@code ContextClosedEvent}, so the shutdown notice
     * has already gone out by then.
     */
    @PreDestroy
    public void stop() {
        if (isEnabled()) {
            this.bot.removeGetUpdatesListener();
            this.bot.shutdown();
        }
    }
}
