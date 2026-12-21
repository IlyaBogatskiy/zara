package com.ibdev.bot.zara.notify;

import com.ibdev.bot.zara.admin.AdminBot;
import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.notify.LogDigestCollector.Entry;
import com.ibdev.bot.zara.notify.LogDigestCollector.Snapshot;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Flushes the day's collected WARN/ERROR events ({@link LogDigestCollector}) to the admin chat through
 * the admin bot ({@link AdminBot}) as a text file, once a day (cron). Nothing is sent on a clean day — the digest exists to
 * surface problems that no dedicated alert reported, so silence means "nothing to report". When the
 * admin bot is disabled the digest is logged as produced-but-undeliverable instead of lost.
 *
 * @author i.bogatskii
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class DailyLogDigestReporter {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private static final Pattern LINK = Pattern.compile("https?://\\S+");
    private static final Pattern NUMBER = Pattern.compile("\\d+");

    /**
     * How many differing texts of one folded problem are printed; the rest are only counted.
     */
    private static final int MAX_VARIANTS = 3;

    private final LogDigestCollector collector;
    private final AdminBot adminBot;
    private final ZaraProperties properties;

    /**
     * The rendered digest ready to ship: a Telegram-safe short {@code caption}, the attached file's
     * {@code fileName}, and its full text {@code body}.
     */
    public record Rendered(String fileName, String caption, String body) {
    }

    @Scheduled(cron = "${zara.log-digest.cron:0 55 23 * * *}", zone = "${zara.log-digest.zone:}")
    public void flush() {
        if (!this.properties.getLogDigest().isEnabled()) {
            return;
        }
        final var snapshot = this.collector.drain();
        if (snapshot.entries().isEmpty()) {
            log.info("Log digest: no WARN/ERROR since the last flush — nothing to send.");
            return;
        }

        final var rendered = render(snapshot, Instant.now(), zoneId());

        if (!this.adminBot.isEnabled()) {
            log.info("Log digest produced ({} entries) but the admin bot is disabled — not delivered.\n{}",
                    snapshot.entries().size(), rendered.body());
            return;
        }

        try {
            this.adminBot.sendDocument(rendered.body().getBytes(StandardCharsets.UTF_8),
                    rendered.fileName(), rendered.caption());
        } catch (final Exception e) {
            log.error("Failed to deliver the daily log digest: {}\n{}", e.getMessage(), rendered.body());
        }
    }

    /**
     * Builds the digest text, its file name and a short caption from a snapshot. Pure (no I/O, no
     * clock of its own — {@code now}/{@code zone} are passed in) so it is directly unit-testable.
     */
    public Rendered render(final Snapshot snapshot, final Instant now, final ZoneId zone) {
        var errors = 0;
        var warns = 0;
        for (final var entry : snapshot.entries()) {
            if ("ERROR".equals(entry.level())) {
                errors++;
            } else {
                warns++;
            }
        }

        final var at = now.atZone(zone);
        final var day = DAY.format(at);
        final var total = snapshot.entries().size();
        final var groups = group(snapshot.entries());

        final var caption = String.format(
                "🗒 Zara: за сутки %d проблемных записей (ERROR %d, WARN %d), разных %d. Подробности в файле.",
                total, errors, warns, groups.size());

        final var body = new StringBuilder();
        body.append("Zara bot — дайджест WARN/ERROR\n");
        body.append("Сформирован: ").append(TIMESTAMP.format(at)).append(" (").append(zone).append(")\n");
        body.append("Всего: ").append(total).append(" (ERROR ").append(errors).append(", WARN ").append(warns)
                .append("), разных: ").append(groups.size());
        if (snapshot.dropped() > 0) {
            body.append("  [+").append(snapshot.dropped()).append(" отброшено: буфер переполнен]");
        }
        body.append('\n');

        for (final var group : groups) {
            appendGroup(body, group, zone);
        }

        return new Rendered("zara-warn-error-" + day + ".txt", caption, body.toString());
    }

    /**
     * One problem of the digest: entries with the same level, logger, message shape and stack trace.
     * {@code entries} are in arrival order.
     */
    private record Group(List<Entry> entries) {
    }

    /**
     * Folds repeats into groups, kept in order of first appearance. A message's shape is the message with
     * every number outside a link replaced: a counter or a duration does not make a new problem, while
     * the numbers in a product link do (two products failing are two problems). Over a day the per-tick
     * WARNs otherwise make thousands of identical lines in which a real problem drowns (2026-12-20).
     */
    private static List<Group> group(final List<Entry> entries) {
        final var groups = new LinkedHashMap<String, List<Entry>>();
        for (final var entry : entries) {
            final var key = entry.level() + '\u0000' + entry.logger() + '\u0000' + shape(entry.message())
                    + '\u0000' + entry.throwable();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
        }
        return groups.values().stream().map(Group::new).toList();
    }

    private static String shape(final String message) {
        if (message == null) {
            return "";
        }
        final var shaped = new StringBuilder();
        final var links = LINK.matcher(message);
        var from = 0;
        while (links.find()) {
            shaped.append(NUMBER.matcher(message.substring(from, links.start())).replaceAll("#"));
            shaped.append(links.group());
            from = links.end();
        }
        shaped.append(NUMBER.matcher(message.substring(from)).replaceAll("#"));
        return shaped.toString();
    }

    private static void appendGroup(final StringBuilder body, final Group group, final ZoneId zone) {
        final var first = group.entries().getFirst();
        final var last = group.entries().getLast();
        body.append("\n────────────────────────────────────────\n");
        if (group.entries().size() > 1) {
            body.append('×').append(group.entries().size()).append("  ");
        }
        body.append(TIMESTAMP.format(Instant.ofEpochMilli(first.timestampMillis()).atZone(zone)));
        if (group.entries().size() > 1) {
            body.append(" … ").append(TIMESTAMP.format(Instant.ofEpochMilli(last.timestampMillis()).atZone(zone)));
        }
        body.append("  ").append(first.level())
                .append("  ").append(first.logger())
                .append("  [").append(first.thread()).append("]\n");

        final var variants = new LinkedHashSet<String>();
        group.entries().forEach(entry -> variants.add(entry.message()));
        variants.stream().limit(MAX_VARIANTS).forEach(message -> body.append("  ").append(message).append('\n'));
        if (variants.size() > MAX_VARIANTS) {
            body.append("  … и ещё ").append(variants.size() - MAX_VARIANTS).append(" вариантов с другими числами\n");
        }
        if (first.throwable() != null) {
            body.append(first.throwable()).append('\n');
        }
    }

    private ZoneId zoneId() {
        final var configured = this.properties.getLogDigest().getZone();
        if (configured == null || configured.isBlank()) {
            return ZoneId.systemDefault();
        }
        return ZoneId.of(configured);
    }
}
