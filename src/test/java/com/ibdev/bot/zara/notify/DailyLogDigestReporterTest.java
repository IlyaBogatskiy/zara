package com.ibdev.bot.zara.notify;

import com.ibdev.bot.zara.admin.AdminBot;
import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.notify.LogDigestCollector.Entry;
import com.ibdev.bot.zara.notify.LogDigestCollector.Snapshot;
import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.request.SendDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * @author i.bogatskii
 */
@ExtendWith(MockitoExtension.class)
class DailyLogDigestReporterTest {

    @Mock
    private LogDigestCollector collector;

    @Mock
    private TelegramBot telegramBot;

    private ZaraProperties properties;
    private DailyLogDigestReporter reporter;

    @BeforeEach
    void setUp() {
        properties = new ZaraProperties();
        properties.getLogDigest().setEnabled(true);
        reporter = new DailyLogDigestReporter(collector, new AdminBot(telegramBot, 555L), properties);
    }

    private static Entry entry(final String level, final String message) {
        return new Entry(0L, level, "com.ibdev.bot.zara.Test", "scheduling-1", message, null);
    }

    private SendDocument captureSentDocument() {
        final var captor = ArgumentCaptor.forClass(SendDocument.class);
        verify(telegramBot).execute(captor.capture());
        return captor.getValue();
    }

    @Test
    void rendersCountsMessagesAndFileName() {
        final var snapshot = new Snapshot(List.of(
                entry("ERROR", "canary mismatch on p06318052"),
                entry("WARN", "Zara API check failed, falling back to Selenium")), 0);

        final var rendered = reporter.render(snapshot, Instant.parse("2026-07-19T20:55:00Z"), ZoneId.of("UTC"));

        assertThat(rendered.fileName()).isEqualTo("zara-warn-error-2026-07-19.txt");
        assertThat(rendered.caption()).contains("ERROR 1", "WARN 1");
        assertThat(rendered.body())
                .contains("canary mismatch on p06318052", "Zara API check failed", "ERROR", "WARN");
    }

    private static Entry at(final String time, final String level, final String logger, final String message) {
        return new Entry(Instant.parse("2026-12-20T" + time + "Z").toEpochMilli(), level, logger, "scheduling-1",
                message, null);
    }

    private static int occurrences(final String text, final String part) {
        return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
    }

    private static final String PAGE_SERVICE = "com.ibdev.bot.zara.service.page.PageServiceImpl";
    private static final String BROWSER_403 = "Browser API availability failed for "
            + "https://www.zara.com/me/en/washed-effect-graphic-t-shirt-p00085145.html?v1=583478208 "
            + "(Browser API blocked: HTTP 403), falling back to a Selenium scrape.";

    /**
     * The 2026-12-20 digest was 46 entries, almost all the same two or three lines once per tick; over a
     * day that is thousands of lines in which a real problem drowns. The same message is printed once,
     * with how many times and over which span it repeated.
     */
    @Test
    void repeatedMessageIsPrintedOnceWithCountAndTimeSpan() {
        final var snapshot = new Snapshot(List.of(
                at("23:37:25", "WARN", PAGE_SERVICE, BROWSER_403),
                at("23:38:07", "WARN", PAGE_SERVICE, BROWSER_403),
                at("23:54:50", "WARN", PAGE_SERVICE, BROWSER_403)), 0);

        final var body = reporter.render(snapshot, Instant.parse("2026-12-20T23:55:00Z"), ZoneId.of("UTC")).body();

        assertThat(occurrences(body, BROWSER_403)).isEqualTo(1);
        assertThat(body).contains("×3", "23:37:25", "23:54:50");
    }

    /**
     * Lines that differ only in a number (a counter, a duration) are one problem. Up to three variants
     * are shown so a differing id stays visible; the rest are counted.
     */
    @Test
    void messagesDifferingOnlyInNumbersFoldTogether() {
        final var tracker = "com.ibdev.bot.zara.service.page.ApiHealthTracker";
        final var snapshot = new Snapshot(List.of(
                at("23:37:59", "WARN", tracker, "API circuit OPEN: 2 consecutive API failures"),
                at("23:40:09", "WARN", tracker, "API circuit OPEN: 3 consecutive API failures"),
                at("23:42:45", "WARN", tracker, "API circuit OPEN: 4 consecutive API failures"),
                at("23:45:16", "WARN", tracker, "API circuit OPEN: 5 consecutive API failures"),
                at("23:47:47", "WARN", tracker, "API circuit OPEN: 6 consecutive API failures")), 0);

        final var body = reporter.render(snapshot, Instant.parse("2026-12-20T23:55:00Z"), ZoneId.of("UTC")).body();

        assertThat(body).contains("×5", "2 consecutive", "3 consecutive", "4 consecutive", "ещё 2");
        assertThat(body).doesNotContain("6 consecutive");
    }

    /**
     * Numbers inside a link are part of what failed (which product), not a counter: two products are two
     * problems.
     */
    @Test
    void differentProductLinksStayApart() {
        final var other = BROWSER_403.replace("p00085145.html?v1=583478208", "p04938325.html?v1=576268995");
        final var snapshot = new Snapshot(List.of(
                at("23:37:25", "WARN", PAGE_SERVICE, BROWSER_403),
                at("23:38:07", "WARN", PAGE_SERVICE, other)), 0);

        final var body = reporter.render(snapshot, Instant.parse("2026-12-20T23:55:00Z"), ZoneId.of("UTC")).body();

        assertThat(body).contains(BROWSER_403, other).doesNotContain("×2");
    }

    @Test
    void sameMessageAtAnotherLevelOrLoggerIsAnotherProblem() {
        final var snapshot = new Snapshot(List.of(
                at("23:37:25", "WARN", PAGE_SERVICE, "boom"),
                at("23:38:07", "ERROR", PAGE_SERVICE, "boom"),
                at("23:39:07", "WARN", "com.ibdev.bot.zara.Other", "boom")), 0);

        final var body = reporter.render(snapshot, Instant.parse("2026-12-20T23:55:00Z"), ZoneId.of("UTC")).body();

        assertThat(occurrences(body, "  boom\n")).isEqualTo(3);
    }

    @Test
    void headerAndCaptionCountEntriesAndDistinctProblems() {
        final var snapshot = new Snapshot(List.of(
                at("23:37:25", "WARN", PAGE_SERVICE, BROWSER_403),
                at("23:38:07", "WARN", PAGE_SERVICE, BROWSER_403),
                at("23:39:07", "ERROR", PAGE_SERVICE, "boom")), 0);

        final var rendered = reporter.render(snapshot, Instant.parse("2026-12-20T23:55:00Z"), ZoneId.of("UTC"));

        assertThat(rendered.body()).contains("Всего: 3 (ERROR 1, WARN 2), разных: 2");
        assertThat(rendered.caption()).contains("разных 2");
    }

    @Test
    void singleEntryKeepsItsStackTrace() {
        final var snapshot = new Snapshot(List.of(new Entry(0L, "ERROR", PAGE_SERVICE, "scheduling-1", "boom",
                "java.lang.IllegalStateException: boom\n\tat x.y(Z.java:1)")), 0);

        final var body = reporter.render(snapshot, Instant.parse("2026-12-20T23:55:00Z"), ZoneId.of("UTC")).body();

        assertThat(body).contains("java.lang.IllegalStateException: boom", "at x.y(Z.java:1)").doesNotContain("×");
    }

    @Test
    void reportsDroppedCountWhenBufferOverflowed() {
        final var snapshot = new Snapshot(List.of(entry("WARN", "w")), 12);

        final var rendered = reporter.render(snapshot, Instant.parse("2026-07-19T20:55:00Z"), ZoneId.of("UTC"));

        assertThat(rendered.body()).contains("+12");
    }

    @Test
    void flushSendsDocumentToAdminChatWhenThereAreEntries() {
        when(collector.drain()).thenReturn(new Snapshot(List.of(entry("ERROR", "boom")), 0));

        reporter.flush();

        final var document = captureSentDocument();
        assertThat(document.getCaption()).contains("ERROR 1");
    }

    @Test
    void flushSendsNothingOnACleanDay() {
        when(collector.drain()).thenReturn(new Snapshot(List.of(), 0));

        reporter.flush();

        verify(telegramBot, never()).execute(any());
    }

    @Test
    void flushDoesNotDrainOrSendWhenDisabled() {
        properties.getLogDigest().setEnabled(false);

        reporter.flush();

        verify(collector, never()).drain();
        verify(telegramBot, never()).execute(any());
    }

    @Test
    void flushLogsButDoesNotSendWhenNoAdminChatConfigured() {
        reporter = new DailyLogDigestReporter(collector, new AdminBot(telegramBot, 0L), properties);
        when(collector.drain()).thenReturn(new Snapshot(List.of(entry("ERROR", "boom")), 0));

        reporter.flush();

        verify(telegramBot, never()).execute(any());
    }
}
