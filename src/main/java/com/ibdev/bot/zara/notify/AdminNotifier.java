package com.ibdev.bot.zara.notify;

import com.ibdev.bot.zara.admin.AdminBot;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Operator alerts about technical problems (selector breakage and the like).
 * Always writes ERROR to the log; messages the operator through the admin bot ({@link AdminBot}) only
 * when it is enabled, and at most once per 6 hours per problem key — no spam on every tick.
 *
 * @author i.bogatskii
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class AdminNotifier {

    private static final long MIN_INTERVAL_MS = 6 * 60 * 60 * 1000L;

    private final AdminBot adminBot;
    private final RecentEvents recentEvents;

    private final Map<String, Long> lastAlertAt = new ConcurrentHashMap<>();

    public void alert(final String key, final String message) {
        log.error("ALERT [{}]: {}", key, message);
        this.recentEvents.record("🔧 " + firstLine(message));

        if (!this.adminBot.isEnabled()) {
            return;
        }

        final var now = System.currentTimeMillis();
        if (!claimInterval(key, now)) {
            return;
        }

        try {
            this.adminBot.sendText("🔧 " + message);
        } catch (final Exception e) {
            this.lastAlertAt.remove(key, now);
            log.error("Failed to deliver admin alert: {}", e.getMessage());
        }
    }

    /**
     * Whether this call may send the alert: the previous one is old enough and no other thread took the
     * turn first. Products are scanned in parallel and fail together, so a plain check-then-put let the
     * same alert through twice.
     */
    private boolean claimInterval(final String key, final long now) {
        final var last = this.lastAlertAt.get(key);
        if (last == null) {
            return this.lastAlertAt.putIfAbsent(key, now) == null;
        }
        return now - last >= MIN_INTERVAL_MS && this.lastAlertAt.replace(key, last, now);
    }

    /**
     * A one-off operational notice (startup, shutdown, a detected outage) — sent every time, with no
     * per-key 6 h throttle, because these are rare intentional events you always want delivered (and a
     * flood of them, e.g. from a crash loop, is itself the signal). Still logs and still no-ops when
     * the admin bot is disabled.
     */
    public void notice(final String message) {
        log.info("ADMIN NOTICE: {}", message);
        this.recentEvents.record("ℹ️ " + firstLine(message));

        if (!this.adminBot.isEnabled()) {
            return;
        }

        try {
            this.adminBot.sendText(message);
        } catch (final Exception e) {
            log.error("Failed to deliver admin notice: {}", e.getMessage());
        }
    }

    /**
     * First line of a (possibly multi-line) message, truncated — the recent-events feed stays compact.
     */
    private String firstLine(final String message) {
        if (message == null) {
            return "";
        }
        final var nl = message.indexOf('\n');
        final var line = (nl >= 0 ? message.substring(0, nl) : message).strip();
        return line.length() > 120 ? line.substring(0, 120) + "…" : line;
    }
}
