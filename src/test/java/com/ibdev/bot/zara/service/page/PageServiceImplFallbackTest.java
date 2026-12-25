package com.ibdev.bot.zara.service.page;

import com.ibdev.bot.zara.client.FakeZaraPage;
import com.ibdev.bot.zara.client.ProductSnapshot;
import com.ibdev.bot.zara.client.WebDriverFactory;
import com.ibdev.bot.zara.client.ZaraApiClient;
import com.ibdev.bot.zara.client.ZaraBlockedException;
import com.ibdev.bot.zara.client.ZaraStoreClosedException;
import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.notify.AdminNotifier;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.web.client.ResourceAccessException;

import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Whatever goes wrong with the fast JSON path (the product page's {@code ?ajax=true}), monitoring keeps
 * running on the Selenium scrape: a block, an error or an empty answer falls back to it, and after
 * repeated failures the circuit breaker stops trying the JSON path for a while. A working JSON path
 * never starts a browser; a product taken off sale is a definite answer, not a failure.
 *
 * @author i.bogatskii
 */
class PageServiceImplFallbackTest {

    private static final String LINK = "https://www.zara.com/me/en/combined-lace-midi-dress-p08613999.html?v1=618972876";

    private final ZaraProperties properties = new ZaraProperties();
    private final WebDriverFactory drivers = mock(WebDriverFactory.class);
    private final ZaraApiClient api = mock(ZaraApiClient.class);
    private final AdminNotifier admin = mock(AdminNotifier.class);
    private final ApiHealthTracker health = new ApiHealthTracker(this.properties, this.admin);
    private final PageServiceImpl service =
            new PageServiceImpl(this.drivers, this.api, this.properties, this.admin, this.health);

    /**
     * The Selenium scrape: a scripted product page whose DOM has M in stock and L out.
     */
    private void seleniumPageAvailable() {
        browserShows(FakeZaraPage.driver(this.properties.getSelectors(), null));
    }

    private void browserShows(final WebDriver driver) {
        when(this.drivers.create()).thenReturn(driver);
        when(this.drivers.createWait(driver)).thenReturn(new WebDriverWait(driver, Duration.ofMillis(200)));
    }

    @Test
    void blockedJsonPathFallsBackToSelenium() {
        when(this.api.checkSizesAvailability(anyString())).thenThrow(new ZaraBlockedException("HTTP 403"));
        seleniumPageAvailable();

        final var snapshot = this.service.checkProductSizesAvailability(LINK);

        assertThat(snapshot.sizes()).containsEntry("M", true).containsEntry("L", false);
        verify(this.drivers).create();
    }

    @Test
    void failingJsonPathFallsBackToSelenium() {
        when(this.api.checkSizesAvailability(anyString())).thenThrow(new IllegalStateException("unexpected JSON"));
        seleniumPageAvailable();

        assertThat(this.service.checkProductSizesAvailability(LINK).sizes()).containsEntry("M", true);
    }

    @Test
    void jsonPathWithoutDataFallsBackToSelenium() {
        when(this.api.checkSizesAvailability(anyString())).thenReturn(null);
        seleniumPageAvailable();

        assertThat(this.service.checkProductSizesAvailability(LINK).sizes()).containsEntry("M", true);
    }

    /**
     * Two failures in a row (the default {@code breaker-trip-threshold}) open the breaker: the next
     * check goes straight to Selenium without another doomed JSON request.
     */
    @Test
    void repeatedFailuresStopTryingTheJsonPathForAWhile() {
        when(this.api.checkSizesAvailability(anyString())).thenThrow(new ZaraBlockedException("HTTP 403"));
        seleniumPageAvailable();

        this.service.checkProductSizesAvailability(LINK);
        this.service.checkProductSizesAvailability(LINK);
        final var third = this.service.checkProductSizesAvailability(LINK);

        assertThat(third.sizes()).containsEntry("M", true);
        verify(this.api, times(2)).checkSizesAvailability(anyString());
    }

    @Test
    void workingJsonPathNeverStartsABrowser() {
        when(this.api.checkSizesAvailability(anyString()))
                .thenReturn(new ProductSnapshot(Map.of("XS", true, "*", true), null));

        assertThat(this.service.checkProductSizesAvailability(LINK).sizes()).containsEntry("XS", true);
        verify(this.drivers, never()).create();
    }

    /**
     * A product taken off sale comes back from the JSON path as {@code {"*": false}}: served as is, no
     * browser, and it does not count against the breaker however often it is checked.
     */
    @Test
    void productTakenOffSaleIsServedByTheJsonPathAndKeepsTheBreakerClosed() {
        when(this.api.checkSizesAvailability(anyString()))
                .thenReturn(new ProductSnapshot(Map.of("*", false), null));

        for (var i = 0; i < 3; i++) {
            assertThat(this.service.checkProductSizesAvailability(LINK).sizes()).containsExactly(Map.entry("*", false));
        }

        verify(this.api, times(3)).checkSizesAvailability(anyString());
        verify(this.drivers, never()).create();
        assertThat(this.health.shouldTryApi()).isTrue();
    }

    /**
     * Connect timeouts on the JSON path reach the operator as a lost connection, not as Akamai.
     */
    @Test
    void connectTimeoutsAreReportedAsALostConnection() {
        this.properties.getApi().setDegradedWindow(2);
        when(this.api.checkSizesAvailability(anyString())).thenThrow(new ResourceAccessException(
                "I/O error on GET request", new HttpConnectTimeoutException("HTTP connect timed out")));
        seleniumPageAvailable();

        this.service.checkProductSizesAvailability(LINK);
        this.service.checkProductSizesAvailability(LINK);

        verify(this.admin).alert(eq("zara-unreachable"), contains("Нет связи с Zara"));
        verify(this.admin, never()).alert(eq("api-degraded"), anyString());
    }

    /**
     * Akamai refusing the browser too leaves the product unchecked: the operator hears about a block,
     * not about outdated selectors — on a check and on a card load alike.
     */
    @Test
    void browserRefusedByAkamaiIsReportedAsABlock() {
        when(this.api.checkSizesAvailability(anyString())).thenThrow(new ZaraBlockedException("HTTP 403"));
        when(this.api.loadProductCard(anyString())).thenThrow(new ZaraBlockedException("HTTP 403"));
        browserShows(FakeZaraPage.accessDeniedPage());

        assertThatThrownBy(() -> this.service.checkProductSizesAvailability(LINK))
                .isInstanceOf(ZaraBlockedException.class);
        assertThatThrownBy(() -> this.service.loadProductCard(LINK)).isInstanceOf(ZaraBlockedException.class);

        verify(this.admin, times(2)).alert(eq("zara-blocked"), contains("Access Denied"));
        verify(this.admin, never()).alert(eq("selenium-parsing"), anyString());
    }
    /**
     * A closed store is announced once under its own key, with the splash page's text, on both paths.
     */
    @Test
    void closedStoreIsReportedAsClosedNotAsBrokenSelectors() {
        when(this.api.checkSizesAvailability(anyString())).thenThrow(new ZaraBlockedException("challenge page"));
        browserShows(FakeZaraPage.storeClosedPage(FakeZaraPage.CLOSED_ANNOUNCEMENT, 0));

        assertThatThrownBy(() -> this.service.checkProductSizesAvailability(LINK))
                .isInstanceOf(ZaraStoreClosedException.class);
        assertThatThrownBy(() -> this.service.loadProductCard(LINK)).isInstanceOf(ZaraStoreClosedException.class);

        verify(this.admin, times(2)).alert(eq("store-closed"), contains("ONLINE 20:00"));
        verify(this.admin, never()).alert(eq("selenium-parsing"), anyString());
    }

    /**
     * While the store is closed Zara answers the JSON path with an Akamai challenge. Those failures say
     * nothing about the API, so they must not add up to an "API degraded" alert.
     */
    @Test
    void closedStoreDoesNotCountAsADegradedApi() {
        this.properties.getApi().setBreakerTripThreshold(0);
        this.properties.getApi().setDegradedWindow(3);
        when(this.api.checkSizesAvailability(anyString())).thenThrow(new ZaraBlockedException("challenge page"));
        browserShows(FakeZaraPage.storeClosedPage(FakeZaraPage.CLOSED_ANNOUNCEMENT, 0));

        for (int i = 0; i < 6; i++) {
            assertThatThrownBy(() -> this.service.checkProductSizesAvailability(LINK))
                    .isInstanceOf(ZaraStoreClosedException.class);
        }

        verify(this.admin, never()).alert(eq("api-degraded"), anyString());
    }
}
