package com.ibdev.bot.zara.notify;

import com.ibdev.bot.zara.admin.AdminBot;
import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.response.SendResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * @author i.bogatskii
 */
@ExtendWith(MockitoExtension.class)
class AdminNotifierTest {

    @Mock
    private TelegramBot telegramBot;

    private final RecentEvents recentEvents = new RecentEvents();

    private AdminNotifier notifier(final Long adminChatId) {
        return new AdminNotifier(new AdminBot(telegramBot, adminChatId), recentEvents);
    }

    @Test
    void noticeIsSentToAdminChatEveryTimeWithoutThrottle() {
        final var notifier = notifier(777L);

        notifier.notice("first");
        notifier.notice("second");

        final var captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(telegramBot, times(2)).execute(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(m -> (String) m.getParameters().get("text"))
                .containsExactly("first", "second");
    }

    @Test
    void noticeIsNotSentWhenNoAdminChatConfigured() {
        final var notifier = notifier(0L);

        notifier.notice("nobody home");

        verify(telegramBot, never()).execute(any());
    }

    @Test
    void alertIsSentThroughTheAdminBot() {
        notifier(777L).alert("k", "selectors broke");

        final var captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(telegramBot).execute(captor.capture());
        assertThat(captor.getValue().getParameters())
                .containsEntry("chat_id", 777L)
                .containsEntry("text", "🔧 selectors broke");
    }

    @Test
    void rejectedAlertIsNotThrottled() {
        final var rejected = mock(SendResponse.class);
        when(rejected.isOk()).thenReturn(false);
        when(rejected.errorCode()).thenReturn(403);
        when(telegramBot.execute(any(SendMessage.class))).thenReturn(rejected);
        final var notifier = notifier(777L);

        notifier.alert("k", "selectors broke");
        notifier.alert("k", "selectors broke");

        verify(telegramBot, times(2)).execute(any(SendMessage.class));
    }

    /**
     * Products are scanned in parallel, so several threads raise the same alert at the same moment
     * (2026-12-25: "selenium-parsing" arrived twice). Only one of them may send it. The threads meet in
     * {@code isEnabled()}, the last step before the throttle, to hit that moment reliably.
     */
    @Test
    void sameAlertFromParallelScansIsSentOnce() throws Exception {
        final var threads = 4;
        final var rounds = 500;
        final var meetingPoint = new CyclicBarrier(threads);
        final var sent = new AtomicInteger();
        final var adminBot = mock(AdminBot.class, invocation -> switch (invocation.getMethod().getName()) {
            case "isEnabled" -> {
                meetingPoint.await(10, TimeUnit.SECONDS);
                yield true;
            }
            case "sendText" -> {
                sent.incrementAndGet();
                yield null;
            }
            default -> null;
        });
        final var notifier = new AdminNotifier(adminBot, recentEvents);

        try (var pool = Executors.newFixedThreadPool(threads)) {
            final var scans = new ArrayList<Future<?>>();
            for (int t = 0; t < threads; t++) {
                scans.add(pool.submit(() -> {
                    for (int round = 0; round < rounds; round++) {
                        notifier.alert("k" + round, "selectors broke");
                    }
                    return null;
                }));
            }
            for (final var scan : scans) {
                scan.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(sent).hasValue(rounds);
    }

    @Test
    void alertSurvivesAdminBotFailure() {
        when(telegramBot.execute(any(SendMessage.class))).thenThrow(new RuntimeException("telegram down"));

        notifier(777L).alert("k", "selectors broke");

        assertThat(recentEvents.recent(10)).isNotEmpty();
    }
}
