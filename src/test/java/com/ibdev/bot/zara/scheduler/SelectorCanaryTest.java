package com.ibdev.bot.zara.scheduler;

import com.ibdev.bot.zara.client.FakeZaraPage;
import com.ibdev.bot.zara.client.ProductSnapshot;
import com.ibdev.bot.zara.client.WebDriverFactory;
import com.ibdev.bot.zara.client.ZaraApiClient;
import com.ibdev.bot.zara.client.ZaraBlockedException;
import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.notify.AdminNotifier;
import com.ibdev.bot.zara.service.subscription.SubscriptionService;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Behaviour spec for the Selenium ↔ API cross-check decision (SelectorCanary.evaluate).
 * The comparison must be on STOCK, not mere key presence: a fully sold-out product, where
 * Selenium collapses to the WHOLE "*" unavailable sentinel while the API still enumerates each
 * size as out-of-stock, is agreement — not a selector mismatch. See
 * docs/reports/2026-07-21_canary-false-alarm-on-soldout.md.
 *
 * @author i.bogatskii
 */
class SelectorCanaryTest {

    private static final String WHOLE = "*";

    private static final String LINK = "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html?v1=576268995";

    /**
     * An embedded product whose linked color agrees with {@link FakeZaraPage}'s DOM: M in stock, L out.
     */
    private static final String EMBEDDED_AGREEING_WITH_DOM = """
            {"name":"polo","detail":{"colors":[{"productId":576268995,"price":3995,
              "sizes":[{"name":"M","availability":"in_stock"},{"name":"L","availability":"out_of_stock"}]}]}}
            """;

    private final SelectorCanary canary = new SelectorCanary(null, null, null, null, null);

    private final ZaraProperties properties = new ZaraProperties();
    private final SubscriptionService subscriptions = mock(SubscriptionService.class);
    private final ZaraApiClient api = mock(ZaraApiClient.class);
    private final WebDriverFactory drivers = mock(WebDriverFactory.class);
    private final AdminNotifier admin = mock(AdminNotifier.class);

    /**
     * A canary over one monitored product whose API is blocked (as Akamai does to a cookieless client)
     * and whose page embeds the given product JSON (null: none) next to {@link FakeZaraPage}'s DOM.
     */
    private SelectorCanary canaryWithBlockedApi(final String embeddedProductJson) {
        final var driver = FakeZaraPage.driver(properties.getSelectors(), embeddedProductJson);
        when(subscriptions.activeProductKeys()).thenReturn(Set.of("04938325"));
        when(subscriptions.getProductRef("04938325")).thenReturn(new SubscriptionService.ProductRef(LINK, "polo"));
        when(api.checkSizesAvailability(LINK)).thenThrow(new ZaraBlockedException("Zara API blocked: HTTP 403"));
        when(drivers.create()).thenReturn(driver);
        when(drivers.createWait(driver)).thenReturn(new WebDriverWait(driver, Duration.ofMillis(200)));
        return new SelectorCanary(subscriptions, api, drivers, admin, properties);
    }

    /**
     * Akamai now blocks the cookieless API client, so the API can be unavailable for good. The canary
     * must not go blind: the page's embedded data, read in the same browser, is the reference instead.
     * Agreeing with the DOM, it stays silent.
     */
    @Test
    void blockedApiFallsBackToEmbeddedDataAndStaysSilentWhenTheDomAgrees() {
        canaryWithBlockedApi(EMBEDDED_AGREEING_WITH_DOM).checkSelectors();

        verify(admin, never()).alert(anyString(), anyString());
    }

    /**
     * The embedded fixture has S in stock, which the DOM does not show: with the API blocked that
     * disagreement is still a selector problem, reported against the embedded data rather than the API.
     */
    @Test
    void blockedApiStillAlertsWhenTheDomDisagreesWithEmbeddedData() {
        canaryWithBlockedApi(FakeZaraPage.viewPayloadFixture()).checkSelectors();

        verify(admin).alert(eq("canary-mismatch"), contains("встроенные данные"));
    }

    /**
     * With neither the API nor embedded data there is nothing to compare against: skip without an alert.
     */
    @Test
    void skipsWhenNeitherApiNorEmbeddedDataIsAvailable() {
        canaryWithBlockedApi(null).checkSelectors();

        verify(admin, never()).alert(anyString(), anyString());
    }

    /**
     * Chrome's own network error page says nothing about the selectors: the canary skips that run
     * instead of alerting that they are outdated (a false alarm on 2026-12-20, ERR_CERT_VERIFIER_CHANGED).
     */
    @Test
    void browserNetworkErrorIsNotReportedAsBrokenSelectors() {
        runCanaryInBrowser(FakeZaraPage.chromeErrorPage("ERR_CERT_VERIFIER_CHANGED"));

        verify(admin, never()).alert(anyString(), anyString());
    }

    /**
     * Akamai's "Access Denied" page says nothing about the selectors either (the false alarm of
     * 2026-12-24 11:56 UTC). The monitoring path reports the block itself.
     */
    @Test
    void browserRefusedByAkamaiIsNotReportedAsBrokenSelectors() {
        runCanaryInBrowser(FakeZaraPage.accessDeniedPage());

        verify(admin, never()).alert(anyString(), anyString());
    }

    /**
     * The splash page of a store closed before a sale has no product to check the selectors on.
     */
    @Test
    void closedStoreIsNotReportedAsBrokenSelectors() {
        runCanaryInBrowser(FakeZaraPage.storeClosedPage(FakeZaraPage.CLOSED_ANNOUNCEMENT, 0));

        verify(admin, never()).alert(anyString(), anyString());
    }

    private void runCanaryInBrowser(final WebDriver driver) {
        when(subscriptions.activeProductKeys()).thenReturn(Set.of("04938325"));
        when(subscriptions.getProductRef("04938325")).thenReturn(new SubscriptionService.ProductRef(LINK, "polo"));
        when(api.checkSizesAvailability(LINK)).thenThrow(new ZaraBlockedException("Zara API blocked: HTTP 403"));
        when(drivers.create()).thenReturn(driver);
        when(drivers.createWait(driver)).thenReturn(new WebDriverWait(driver, Duration.ofMillis(200)));

        new SelectorCanary(subscriptions, api, drivers, admin, properties).checkSelectors();
    }

    private static Map<String, Boolean> sizes(final Object... pairs) {
        final var map = new LinkedHashMap<String, Boolean>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (Boolean) pairs[i + 1]);
        }
        return map;
    }

    /**
     * The canary exists to catch broken CSS selectors, so it must read the DOM even though the
     * Selenium path now prefers the page's embedded product data. Here the API and the DOM agree
     * (M in stock, L out) while the embedded data lists other sizes: reading the embedded data would
     * raise a false mismatch, reading the DOM stays silent.
     */
    @Test
    void checksTheSelectorsNotTheEmbeddedData() {
        final var link = "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html?v1=576268995";
        final var properties = new ZaraProperties();
        final var subscriptions = mock(SubscriptionService.class);
        final var api = mock(ZaraApiClient.class);
        final var drivers = mock(WebDriverFactory.class);
        final var admin = mock(AdminNotifier.class);
        final var driver = FakeZaraPage.driver(properties.getSelectors(), FakeZaraPage.viewPayloadFixture());
        when(subscriptions.activeProductKeys()).thenReturn(Set.of("04938325"));
        when(subscriptions.getProductRef("04938325")).thenReturn(new SubscriptionService.ProductRef(link, "polo"));
        when(api.checkSizesAvailability(link))
                .thenReturn(new ProductSnapshot(sizes("M", true, "L", false, WHOLE, true), null));
        when(drivers.create()).thenReturn(driver);
        when(drivers.createWait(driver)).thenReturn(new WebDriverWait(driver, Duration.ofMillis(200)));

        new SelectorCanary(subscriptions, api, drivers, admin, properties).checkSelectors();

        verify(admin, never()).alert(anyString(), anyString());
    }

    /**
     * The reported incident: product fully sold out, Selenium shows the "product unavailable" page
     * and returns only {"*": false}, the API still lists every size as out-of-stock. They agree —
     * nothing is buyable — so the canary must stay silent.
     */
    @Test
    void agreesWhenProductFullySoldOut() {
        final var api = sizes("XS", false, "S", false, "M", false, "L", false, "XL", false, WHOLE, false);
        final var selenium = sizes(WHOLE, false);

        assertThat(canary.evaluate(api, selenium)).isEmpty();
    }

    /**
     * A size the API reports out-of-stock that Selenium simply didn't enumerate is noise, not a
     * selector failure — the size isn't buyable either way. No alert.
     */
    @Test
    void ignoresMissingOutOfStockSize() {
        final var api = sizes("XS", false, "S", true, WHOLE, true);
        final var selenium = sizes("S", true, WHOLE, true);

        assertThat(canary.evaluate(api, selenium)).isEmpty();
    }

    /**
     * The failure that actually matters: the API sees buyable stock while Selenium shows the whole
     * product as unavailable — likely a bot-challenge / geo-block or a broken availability parse.
     * Must alert, and the message must point at "unavailable", not the old "not found" phrasing.
     */
    @Test
    void alertsWhenSeleniumBlindButApiHasStock() {
        final var api = sizes("XS", true, "S", false, "M", false, "L", false, "XL", false, WHOLE, true);
        final var selenium = sizes(WHOLE, false);

        final var problems = canary.evaluate(api, selenium);

        assertThat(problems).isNotEmpty();
        assertThat(String.join("\n", problems))
                .contains("XS")
                .contains("недоступ");
    }

    /**
     * A genuine per-size stock disagreement — API in stock, Selenium out of stock — is the classic
     * selector-drift signal and must alert.
     */
    @Test
    void alertsOnPerSizeStockMismatch() {
        final var api = sizes("M", true, WHOLE, true);
        final var selenium = sizes("M", false, WHOLE, false);

        final var problems = canary.evaluate(api, selenium);

        assertThat(problems).isNotEmpty();
        assertThat(String.join("\n", problems)).contains("M");
    }

    /**
     * When the stock matches size by size, there is nothing to report.
     */
    @Test
    void silentWhenStockAgrees() {
        final var api = sizes("M", true, "L", false, WHOLE, true);
        final var selenium = sizes("M", true, "L", false, WHOLE, true);

        assertThat(canary.evaluate(api, selenium)).isEmpty();
    }
}
