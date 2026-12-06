package com.ibdev.bot.zara.admin;

import com.ibdev.bot.zara.config.ZaraProperties;
import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.request.GetMe;
import com.pengrad.telegrambot.request.SendDocument;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.response.SendResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The optional operator bot: enabled only with its own token and an admin chat, otherwise every
 * operation is a silent no-op so the application runs without it.
 */
@ExtendWith(MockitoExtension.class)
class AdminBotTest {

    private static final long ADMIN = 555L;

    @Mock
    private TelegramBot bot;

    private static ZaraProperties props(final Long adminChatId) {
        final var props = new ZaraProperties();
        props.setAdminChatId(adminChatId);
        return props;
    }

    /**
     * What Telegram answers when the operator has not pressed /start in a fresh admin bot: pengrad
     * returns {@code ok=false} instead of throwing.
     */
    private static SendResponse rejected() {
        final var response = mock(SendResponse.class);
        when(response.isOk()).thenReturn(false);
        when(response.errorCode()).thenReturn(403);
        when(response.description()).thenReturn("Forbidden: bot can't initiate conversation with a user");
        return response;
    }

    @Test
    void rejectedSendFailsWithTelegramReason() {
        final var textRejected = rejected();
        final var documentRejected = rejected();
        when(bot.execute(any(SendMessage.class))).thenReturn(textRejected);
        when(bot.execute(any(SendDocument.class))).thenReturn(documentRejected);
        final var admin = new AdminBot(bot, ADMIN);

        assertThatThrownBy(() -> admin.sendText("hi"))
                .hasMessageContaining("403")
                .hasMessageContaining("/start");
        assertThatThrownBy(() -> admin.sendDocument("x".getBytes(), "d.txt", "cap"))
                .hasMessageContaining("403");
    }

    @Test
    void enabledSendsTextToAdminChat() {
        new AdminBot(bot, ADMIN).sendText("hi");

        final var captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(bot).execute(captor.capture());
        assertThat(captor.getValue().getParameters())
                .containsEntry("chat_id", ADMIN)
                .containsEntry("text", "hi");
    }

    @Test
    void disabledWithoutToken() {
        final var admin = new AdminBot(null, ADMIN);

        assertThat(admin.isEnabled()).isFalse();
        admin.sendText("hi");
        admin.sendDocument("x".getBytes(), "d.txt", "cap");
        admin.setUpdatesListener(updates -> UpdatesListener.CONFIRMED_UPDATES_ALL);
        assertThat(admin.execute(new GetMe())).isNull();
        admin.stop();
    }

    @Test
    void disabledWithoutAdminChat() {
        for (final Long chat : new Long[]{0L, null}) {
            final var admin = new AdminBot(bot, chat);

            assertThat(admin.isEnabled()).as("chat %s", chat).isFalse();
            admin.sendText("hi");
        }
        verifyNoInteractions(bot);
    }

    @Test
    void disabledWhenTokenEqualsUserToken() {
        assertThat(new AdminBot("123:abc", "123:abc", props(ADMIN)).isEnabled()).isFalse();
        assertThat(new AdminBot("", "123:abc", props(ADMIN)).isEnabled()).isFalse();
        assertThat(new AdminBot("999:admin", "123:abc", props(0L)).isEnabled()).isFalse();
        assertThat(new AdminBot("999:admin", "123:abc", props(ADMIN)).isEnabled()).isTrue();
    }

    @Test
    void isAdminOnlyForConfiguredChat() {
        final var enabled = new AdminBot(bot, ADMIN);
        assertThat(enabled.isAdmin(ADMIN)).isTrue();
        assertThat(enabled.isAdmin(1L)).isFalse();

        assertThat(new AdminBot(null, ADMIN).isAdmin(ADMIN)).isFalse();
    }

    @Test
    void sendsDigestAsTextDocument() {
        new AdminBot(bot, ADMIN).sendDocument("x".getBytes(), "d.txt", "cap");

        final var captor = ArgumentCaptor.forClass(SendDocument.class);
        verify(bot).execute(captor.capture());
        assertThat(captor.getValue().getParameters())
                .containsEntry("chat_id", ADMIN)
                .containsEntry("caption", "cap");
    }

    @Test
    void stopRemovesListenerAndShutsDown() {
        new AdminBot(bot, ADMIN).stop();

        final InOrder order = inOrder(bot);
        order.verify(bot).removeGetUpdatesListener();
        order.verify(bot).shutdown();
    }

    @Test
    void stopOnDisabledBotTouchesNothing() {
        new AdminBot(bot, 0L).stop();

        verifyNoInteractions(bot);
    }
}
