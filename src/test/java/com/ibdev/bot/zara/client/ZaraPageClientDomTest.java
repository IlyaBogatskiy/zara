package com.ibdev.bot.zara.client;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ibdev.bot.zara.config.ZaraProperties;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.slf4j.LoggerFactory;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The CSS-selector path against the failures seen live on 2026-12-20 in the Docker Chrome: an
 * add-to-cart click that the page drops (about one load in ten; a second click opened the sizes popup
 * at once), and Chrome's own network error page shown instead of the product. Neither is a selector
 * breakage, so neither may surface as {@link ZaraParsingException}, which alerts the operator that the
 * selectors are outdated.
 *
 * @author i.bogatskii
 */
class ZaraPageClientDomTest {

    private static final String LINK =
            "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html?v1=576268995";

    private final ZaraProperties.Selectors selectors = new ZaraProperties().getSelectors();

    private static ZaraPageClient client(final WebDriver driver, final Duration wait) {
        return new ZaraPageClient(driver, new WebDriverWait(driver, wait), new ZaraProperties().getSelectors(),
                Duration.ofMillis(20));
    }

    @Test
    void lostAddToCartClickIsRepeated() {
        final var driver = FakeZaraPage.driver(this.selectors, null, 2);

        final var snapshot = client(driver, Duration.ofSeconds(2)).checkSizesAvailabilityViaDom(LINK);

        assertThat(snapshot.sizes()).containsExactly(
                Map.entry("M", true),
                Map.entry("L", false),
                Map.entry("*", true));
    }

    /**
     * Re-clicking is bounded: a popup that does not open after a few clicks is a real DOM problem.
     */
    @Test
    void popupThatNeverOpensIsStillASelectorFailure() {
        final var driver = FakeZaraPage.driver(this.selectors, null, 4);

        assertThatThrownBy(() -> client(driver, Duration.ofSeconds(1)).checkSizesAvailabilityViaDom(LINK))
                .isInstanceOf(ZaraParsingException.class);
    }

    @Test
    void chromeErrorPageIsALoadFailureNotASelectorFailure() {
        final var driver = FakeZaraPage.chromeErrorPage("ERR_CERT_VERIFIER_CHANGED");

        assertThatThrownBy(() -> client(driver, Duration.ofMillis(300)).checkSizesAvailability(LINK))
                .isInstanceOf(ZaraPageLoadException.class)
                .isNotInstanceOf(ZaraParsingException.class)
                .hasMessageContaining("ERR_CERT_VERIFIER_CHANGED");
    }

    @Test
    void chromeErrorPageFailsEveryEntryPointTheSameWay() {
        final var driver = FakeZaraPage.chromeErrorPage("ERR_CONNECTION_RESET");
        final var client = client(driver, Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailabilityViaDom(LINK)).isInstanceOf(ZaraPageLoadException.class);
        assertThatThrownBy(() -> client.loadProductCard(LINK)).isInstanceOf(ZaraPageLoadException.class);
    }

    /**
     * The 2026-12-21 canary alert: Chrome hit the page-load cap ("Timed out receiving message from
     * renderer") and the canary reported outdated selectors. A page that did not load is a load failure.
     */
    @Test
    void pageLoadTimeoutIsALoadFailureNotASelectorFailure() {
        final var client = client(FakeZaraPage.timingOutPage(), Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailability(LINK))
                .isInstanceOf(ZaraPageLoadException.class)
                .hasMessageContaining("timed out")
                .hasCauseInstanceOf(TimeoutException.class);
        assertThatThrownBy(() -> client.checkSizesAvailabilityViaDom(LINK)).isInstanceOf(ZaraPageLoadException.class);
        assertThatThrownBy(() -> client.loadProductCard(LINK)).isInstanceOf(ZaraPageLoadException.class);
    }

    /**
     * Chromedriver throws from {@code get} for most network failures instead of showing Chrome's error
     * page (248 times ERR_NAME_NOT_RESOLVED on 2026-12-24/25). It is the same load failure; the message
     * keeps only the code, without Selenium's session details, so repeats fold in the log digest.
     */
    @Test
    void networkErrorThrownByTheDriverIsALoadFailure() {
        final var client = client(FakeZaraPage.failingToLoad(new WebDriverException(
                "unknown error: net::ERR_NAME_NOT_RESOLVED\n  (Session info: chrome=159.0.8154.58)")),
                Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailability(LINK))
                .isInstanceOf(ZaraPageLoadException.class)
                .hasMessage("Browser could not load " + LINK + ": ERR_NAME_NOT_RESOLVED");
        assertThatThrownBy(() -> client.checkSizesAvailabilityViaDom(LINK)).isInstanceOf(ZaraPageLoadException.class);
        assertThatThrownBy(() -> client.loadProductCard(LINK)).isInstanceOf(ZaraPageLoadException.class);
    }

    /**
     * A driver failure that is not about the network (a dead session) must not pass for one.
     */
    @Test
    void otherDriverFailuresAreNotLoadFailures() {
        final var client = client(FakeZaraPage.failingToLoad(new WebDriverException("invalid session id")),
                Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailability(LINK))
                .isInstanceOf(WebDriverException.class)
                .hasMessageContaining("invalid session id");
    }

    /**
     * Akamai's "Access Denied" page in the browser is a block, not outdated selectors: every "selectors
     * may be outdated" dump of 2026-12-24 was this page.
     */
    @Test
    void accessDeniedPageIsABlockNotASelectorFailure() {
        final var client = client(FakeZaraPage.accessDeniedPage(), Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailability(LINK))
                .isInstanceOf(ZaraBlockedException.class)
                .hasMessageContaining("Access Denied");
        assertThatThrownBy(() -> client.checkSizesAvailabilityViaDom(LINK)).isInstanceOf(ZaraBlockedException.class);
        assertThatThrownBy(() -> client.loadProductCard(LINK)).isInstanceOf(ZaraBlockedException.class);
    }

    /**
     * Zara closes the whole online store before a sale and shows a splash page instead of the product
     * (2026-12-25). The selectors are fine; the splash text says when the store opens again.
     */
    @Test
    void closedStoreIsNotASelectorFailure() {
        final var client = client(FakeZaraPage.storeClosedPage(FakeZaraPage.CLOSED_ANNOUNCEMENT, 1), Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailability(LINK))
                .isInstanceOfSatisfying(ZaraStoreClosedException.class, e ->
                        assertThat(e.announcement()).isEqualTo(FakeZaraPage.CLOSED_ANNOUNCEMENT));
        assertThatThrownBy(() -> client.checkSizesAvailabilityViaDom(LINK)).isInstanceOf(ZaraStoreClosedException.class);
        assertThatThrownBy(() -> client.loadProductCard(LINK)).isInstanceOf(ZaraStoreClosedException.class);
    }

    @Test
    void closedStoreIsRecognizedWithoutItsText() {
        final var client = client(FakeZaraPage.storeClosedPage(null, 0), Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailability(LINK))
                .isInstanceOfSatisfying(ZaraStoreClosedException.class, e -> assertThat(e.announcement()).isNull());
    }

    /**
     * Every page load logs how long it took and where the time went, from the browser's own Navigation
     * Timing, so a slow tick can be traced to the server response, the page's scripts or its resources.
     */
    @Test
    void pageLoadLogsItsStages() {
        final var appender = capture();
        try {
            client(FakeZaraPage.driver(this.selectors, null), Duration.ofSeconds(1)).checkSizesAvailability(LINK);
        } finally {
            release(appender);
        }

        assertThat(appender.list).map(ILoggingEvent::getFormattedMessage)
                .anySatisfy(line -> assertThat(line)
                        .startsWith("Page loaded in ")
                        .contains("response 312 ms", "DOM ready 2405 ms", "load 4118 ms", "187 resources", LINK));
    }

    /**
     * A load slower than the threshold also names the page's slowest resources (Resource Timing), so the
     * log shows which script or request held the page up.
     */
    @Test
    void slowPageLoadNamesItsSlowestResources() {
        final var appender = capture();
        try {
            timedClient(Duration.ZERO).checkSizesAvailability(LINK);
        } finally {
            release(appender);
        }

        assertThat(appender.list).map(ILoggingEvent::getFormattedMessage)
                .anySatisfy(line -> assertThat(line)
                        .startsWith("Slowest resources of ")
                        .contains(LINK)
                        .contains(FakeZaraPage.SLOWEST_RESOURCES.get(0) + "; " + FakeZaraPage.SLOWEST_RESOURCES.get(1)));
    }

    @Test
    void fastPageLoadDoesNotListResources() {
        final var appender = capture();
        try {
            timedClient(Duration.ofMinutes(1)).checkSizesAvailability(LINK);
        } finally {
            release(appender);
        }

        assertThat(appender.list).map(ILoggingEvent::getFormattedMessage)
                .noneSatisfy(line -> assertThat(line).startsWith("Slowest resources of "));
    }

    private ZaraPageClient timedClient(final Duration slowLoad) {
        final var driver = FakeZaraPage.driver(this.selectors, null);
        return new ZaraPageClient(driver, new WebDriverWait(driver, Duration.ofSeconds(1)), this.selectors,
                Duration.ofMillis(20), slowLoad);
    }

    @Test
    void pageLoadTimeoutIsLogged() {
        final var appender = capture();
        try {
            assertThatThrownBy(() -> client(FakeZaraPage.timingOutPage(), Duration.ofMillis(300))
                    .checkSizesAvailability(LINK)).isInstanceOf(ZaraPageLoadException.class);
        } finally {
            release(appender);
        }

        assertThat(appender.list).map(ILoggingEvent::getFormattedMessage)
                .anySatisfy(line -> assertThat(line).startsWith("Page load timed out after ").contains(LINK));
    }

    private static ListAppender<ILoggingEvent> capture() {
        final var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(ZaraPageClient.class)).addAppender(appender);
        return appender;
    }

    private static void release(final ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(ZaraPageClient.class)).detachAppender(appender);
    }
}
