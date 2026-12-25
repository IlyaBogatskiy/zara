package com.ibdev.bot.zara.service.page;

import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.notify.AdminNotifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static com.ibdev.bot.zara.service.page.ApiOutcome.BLOCKED;
import static com.ibdev.bot.zara.service.page.ApiOutcome.NO_DATA;
import static com.ibdev.bot.zara.service.page.ApiOutcome.SERVED;
import static com.ibdev.bot.zara.service.page.ApiOutcome.UNREACHABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * @author i.bogatskii
 */
@ExtendWith(MockitoExtension.class)
class ApiHealthTrackerTest {

    @Mock
    private AdminNotifier adminNotifier;

    private ApiHealthTracker tracker(final int window, final double threshold) {
        final var props = new ZaraProperties();
        props.getApi().setDegradedWindow(window);
        props.getApi().setDegradedThreshold(threshold);
        return new ApiHealthTracker(props, adminNotifier);
    }

    private void feed(final ApiHealthTracker tracker, final ApiOutcome outcome, final int times) {
        for (int i = 0; i < times; i++) {
            tracker.recordApiOutcome(outcome);
        }
    }

    @Test
    void doesNotAlertWhileTheApiIsHealthy() {
        final var tracker = tracker(4, 0.5);

        feed(tracker, SERVED, 10);

        verify(adminNotifier, never()).alert(any(), any());
    }

    @Test
    void doesNotAlertBeforeTheWindowIsFull() {
        final var tracker = tracker(4, 0.5);

        feed(tracker, BLOCKED, 3);

        verify(adminNotifier, never()).alert(any(), any());
    }

    @Test
    void alertsWhenFallbackRateExceedsThreshold() {
        final var tracker = tracker(4, 0.5);

        feed(tracker, SERVED, 1);
        feed(tracker, BLOCKED, 3);

        verify(adminNotifier).alert(eq("api-degraded"), any());
    }

    @Test
    void doesNotAlertAtOrBelowThreshold() {
        final var tracker = tracker(4, 0.5);

        feed(tracker, SERVED, 2);
        feed(tracker, BLOCKED, 2);

        verify(adminNotifier, never()).alert(any(), any());
    }

    @Test
    void disabledWhenWindowIsZero() {
        final var tracker = tracker(0, 0.5);

        feed(tracker, BLOCKED, 50);

        verify(adminNotifier, never()).alert(any(), any());
    }

    /**
     * 2026-12-24/25: the VPN dropped most connections and the operator was told Akamai was tightening.
     * Requests that never got an answer are a connection problem, under a key of their own so the
     * 6 h throttle of one alert never mutes the other.
     */
    @Test
    void lostConnectionIsReportedAsANetworkProblemNotAkamai() {
        final var tracker = tracker(4, 0.5);

        feed(tracker, SERVED, 1);
        feed(tracker, UNREACHABLE, 3);

        assertThat(alertText("zara-unreachable"))
                .contains("Нет связи с Zara", "3 из 4", "VPN")
                .doesNotContain("закручивает гайки");
        verify(adminNotifier, never()).alert(eq("api-degraded"), any());
    }

    @Test
    void refusedRequestsStillPointAtAkamai() {
        final var tracker = tracker(4, 0.5);

        feed(tracker, SERVED, 1);
        feed(tracker, BLOCKED, 3);

        assertThat(alertText("api-degraded")).contains("Akamai", "3 из 4");
        verify(adminNotifier, never()).alert(eq("zara-unreachable"), any());
    }

    @Test
    void answersWithoutDataDoNotBlameAkamai() {
        final var tracker = tracker(4, 0.5);

        feed(tracker, SERVED, 1);
        feed(tracker, NO_DATA, 3);

        assertThat(alertText("api-degraded")).contains("без данных", "3 из 4").doesNotContain("Akamai");
    }

    /**
     * The most frequent failure names the cause: a few 403s among many timeouts stay a network problem.
     */
    @Test
    void theMostFrequentFailureNamesTheCause() {
        final var tracker = tracker(5, 0.5);

        feed(tracker, SERVED, 1);
        feed(tracker, BLOCKED, 1);
        feed(tracker, UNREACHABLE, 3);

        assertThat(alertText("zara-unreachable")).contains("3 из 5");
        verify(adminNotifier, never()).alert(eq("api-degraded"), any());
    }

    private String alertText(final String key) {
        final var text = ArgumentCaptor.forClass(String.class);
        verify(adminNotifier).alert(eq(key), text.capture());
        return text.getValue();
    }

    private ApiHealthTracker breaker(final int tripThreshold, final long cooldownMs) {
        final var props = new ZaraProperties();
        props.getApi().setDegradedWindow(0);
        props.getApi().setBreakerTripThreshold(tripThreshold);
        props.getApi().setBreakerCooldownMs(cooldownMs);
        return new ApiHealthTracker(props, adminNotifier);
    }

    @Test
    void breakerClosedInitiallyTriesApi() {
        assertThat(breaker(2, 1000).shouldTryApi(0)).isTrue();
    }

    @Test
    void breakerTripsAfterConsecutiveFailures() {
        final var t = breaker(2, 1000);

        t.recordApiOutcome(BLOCKED, 0);
        assertThat(t.shouldTryApi(0)).as("1 failure — not yet tripped").isTrue();
        t.recordApiOutcome(BLOCKED, 0);
        assertThat(t.shouldTryApi(500)).as("2 failures — open during cooldown").isFalse();
    }

    @Test
    void breakerHalfOpensAfterCooldown() {
        final var t = breaker(2, 1000);
        t.recordApiOutcome(BLOCKED, 0);
        t.recordApiOutcome(BLOCKED, 0);

        assertThat(t.shouldTryApi(500)).isFalse();
        assertThat(t.shouldTryApi(1000)).as("cooldown elapsed — re-probe").isTrue();
    }

    @Test
    void breakerClosesOnSuccessfulProbe() {
        final var t = breaker(2, 1000);
        t.recordApiOutcome(BLOCKED, 0);
        t.recordApiOutcome(BLOCKED, 0);

        t.recordApiOutcome(SERVED, 1000);

        assertThat(t.shouldTryApi(1001)).isTrue();
    }

    @Test
    void breakerReopensOnFailedProbe() {
        final var t = breaker(2, 1000);
        t.recordApiOutcome(BLOCKED, 0);
        t.recordApiOutcome(BLOCKED, 0);

        t.recordApiOutcome(BLOCKED, 1000);

        assertThat(t.shouldTryApi(1500)).as("failed probe re-opens").isFalse();
        assertThat(t.shouldTryApi(2000)).isTrue();
    }

    @Test
    void breakerDisabledWhenThresholdZero() {
        final var t = breaker(0, 1000);

        t.recordApiOutcome(BLOCKED, 0);
        t.recordApiOutcome(BLOCKED, 0);
        t.recordApiOutcome(BLOCKED, 0);

        assertThat(t.shouldTryApi(0)).isTrue();
    }
}
