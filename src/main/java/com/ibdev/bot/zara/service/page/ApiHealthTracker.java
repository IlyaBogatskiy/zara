package com.ibdev.bot.zara.service.page;

import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.notify.AdminNotifier;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Collections;

/**
 * Tracks how often the fast JSON API path serves a request versus falls back to Selenium, over a
 * sliding window of recent attempts. When the fallback rate over a full window crosses the configured
 * threshold, the admin chat is alerted (throttled by {@link AdminNotifier}). The most frequent failure
 * in the window words the alert: requests that never got an answer are a connection problem on the
 * bot's side ({@code zara-unreachable}), refusals mean Akamai is tightening and the bot is limping on
 * the slow Selenium path ({@code api-degraded}). A single transient API error never trips it; only a
 * sustained rate does.
 *
 * @author i.bogatskii
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class ApiHealthTracker {

    private final ZaraProperties properties;
    private final AdminNotifier adminNotifier;

    private final ArrayDeque<ApiOutcome> window = new ArrayDeque<>();

    private final Object breakerLock = new Object();
    private int consecutiveFailures;
    private long openUntil;

    /**
     * Records one API attempt (anything but {@link ApiOutcome#SERVED} made the caller fall back to
     * Selenium) and, once the window is full and the fallback rate exceeds the threshold, alerts the
     * admin. No-op when the watchdog is disabled.
     */
    public void recordApiOutcome(final ApiOutcome outcome) {
        recordApiOutcome(outcome, System.currentTimeMillis());
    }

    void recordApiOutcome(final ApiOutcome outcome, final long now) {
        updateBreaker(outcome, now);
        updateWindow(outcome);
    }

    /**
     * Empties the alert window. While Zara keeps the store closed it answers the API with an Akamai
     * challenge (2026-12-25); those failures say nothing about the API's health. The circuit breaker is
     * left alone: skipping the API is still right, and it re-probes by itself.
     */
    public void forgetRecentOutcomes() {
        synchronized (this.window) {
            this.window.clear();
        }
    }

    /**
     * Circuit breaker: whether the API is worth trying right now. Open (in cooldown after repeated
     * failures) → false, so the caller goes straight to Selenium and monitoring never stalls. When the
     * cooldown has elapsed it returns true again for a single re-probe. Disabled → always true.
     */
    public boolean shouldTryApi() {
        return shouldTryApi(System.currentTimeMillis());
    }

    boolean shouldTryApi(final long now) {
        if (this.properties.getApi().getBreakerTripThreshold() <= 0) {
            return true;
        }
        synchronized (this.breakerLock) {
            return this.openUntil == 0 || now >= this.openUntil;
        }
    }

    private void updateBreaker(final ApiOutcome outcome, final long now) {
        final var threshold = this.properties.getApi().getBreakerTripThreshold();
        if (threshold <= 0) {
            return;
        }
        synchronized (this.breakerLock) {
            if (outcome == ApiOutcome.SERVED) {
                this.consecutiveFailures = 0;
                this.openUntil = 0;
                return;
            }
            this.consecutiveFailures++;
            if (this.consecutiveFailures >= threshold) {
                this.openUntil = now + this.properties.getApi().getBreakerCooldownMs();
                log.warn("API circuit OPEN: {} consecutive API failures — skipping API for {} ms, on Selenium.",
                        this.consecutiveFailures, this.properties.getApi().getBreakerCooldownMs());
            }
        }
    }

    private void updateWindow(final ApiOutcome outcome) {
        final var size = this.properties.getApi().getDegradedWindow();
        if (size <= 0) {
            return;
        }
        final var threshold = this.properties.getApi().getDegradedThreshold();

        final int unreachable;
        final int blocked;
        final int noData;
        final int total;
        synchronized (this.window) {
            this.window.addLast(outcome);
            while (this.window.size() > size) {
                this.window.pollFirst();
            }
            if (this.window.size() < size) {
                return;
            }
            total = this.window.size();
            unreachable = Collections.frequency(this.window, ApiOutcome.UNREACHABLE);
            blocked = Collections.frequency(this.window, ApiOutcome.BLOCKED);
            noData = Collections.frequency(this.window, ApiOutcome.NO_DATA);
        }

        final var fallbacks = unreachable + blocked + noData;
        if ((double) fallbacks / total <= threshold) {
            return;
        }
        if (unreachable >= Math.max(blocked, noData)) {
            this.adminNotifier.alert("zara-unreachable", String.format(
                    "📡 Нет связи с Zara: %d из %d последних запросов остались без ответа (таймаут, DNS или "
                            + "обрыв соединения). Похоже на сеть, а не на блокировку: проверьте интернет и "
                            + "VPN/прокси на машине с ботом. Пока связи нет, изменения наличия могут быть пропущены.",
                    unreachable, total));
            return;
        }
        this.adminNotifier.alert("api-degraded", String.format(
                "🌐 API Zara деградирует: %d из %d последних запросов ушли в Selenium-fallback (>%.0f%%). %s",
                fallbacks, total, threshold * 100, blocked >= noData
                        ? "Чаще всего — отказ Akamai (" + blocked + "): возможно, он закручивает гайки."
                        : "Чаще всего — ответ без данных о товаре (" + noData + "): возможно, Zara изменила формат."));
    }

    /**
     * Point-in-time view of the sliding window for the admin status screen.
     */
    public record Snapshot(int total, int fallbacks, boolean breakerOpen) {
        public double fallbackRate() {
            return this.total == 0 ? 0.0 : (double) this.fallbacks / this.total;
        }
    }

    public Snapshot snapshot() {
        final int total;
        final int fallbacks;
        synchronized (this.window) {
            total = this.window.size();
            fallbacks = (int) this.window.stream().filter(recorded -> recorded != ApiOutcome.SERVED).count();
        }
        final boolean open;
        synchronized (this.breakerLock) {
            open = this.openUntil != 0 && System.currentTimeMillis() < this.openUntil;
        }
        return new Snapshot(total, fallbacks, open);
    }
}
