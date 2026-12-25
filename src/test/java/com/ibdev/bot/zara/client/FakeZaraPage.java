package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import org.mockito.invocation.InvocationOnMock;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.mockito.Answers.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

/**
 * A scripted product page for Selenium-path tests, no browser involved. The page embeds a given
 * product JSON as {@code window.zara.viewPayload.product} (null: none), reports
 * {@code document.readyState == "complete"}, and its DOM has an add-to-cart button and two size rows,
 * M in stock and L out of stock — sizes that differ from the fixture's, so a result shows which source
 * produced it.
 *
 * @author i.bogatskii
 */
public final class FakeZaraPage {

    private FakeZaraPage() {
    }

    /**
     * The real viewPayload product of a live page: S-M in stock, L-XL coming_soon, 39.95 EUR, color
     * productId 576268995.
     */
    public static String viewPayloadFixture() {
        try (var in = FakeZaraPage.class.getResourceAsStream("/fixtures/zara-page-view-payload-product.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static WebDriver driver(final ZaraProperties.Selectors selectors, final String embeddedProductJson) {
        return driver(selectors, embeddedProductJson, 0);
    }

    /**
     * A page whose sizes popup opens only on the {@code clicksToOpenPopup}-th add-to-cart click (0: the
     * size rows are there before any click). Live, a click that lands before the page's scripts are
     * ready is lost: about one load in ten in the Docker Chrome on 2026-12-20, and a second click opened
     * the popup at once.
     */
    public static WebDriver driver(final ZaraProperties.Selectors selectors, final String embeddedProductJson,
                                   final int clicksToOpenPopup) {
        final var clicks = new AtomicInteger();
        final var addToCart = element(Map.of(), "", clicks);
        final var rows = List.of(
                sizeRow(selectors, "M", "size-in-stock"),
                sizeRow(selectors, "L", "size-out-of-stock"));
        final Supplier<List<WebElement>> visibleRows =
                () -> clicks.get() >= clicksToOpenPopup ? rows : List.of();

        return mock(WebDriver.class, withSettings()
                .extraInterfaces(JavascriptExecutor.class)
                .defaultAnswer(invocation -> switch (invocation.getMethod().getName()) {
                    case "executeScript" -> script(invocation, embeddedProductJson, null);
                    case "findElements" -> matches(invocation, selectors.getSizeRow()) ? visibleRows.get() : List.of();
                    case "findElement" -> {
                        if (matches(invocation, selectors.getAddToCart())) {
                            yield addToCart;
                        }
                        if (matches(invocation, selectors.getSizeRow()) && !visibleRows.get().isEmpty()) {
                            yield rows.getFirst();
                        }
                        throw new NoSuchElementException(invocation.getArgument(0).toString());
                    }
                    default -> RETURNS_DEFAULTS.answer(invocation);
                }));
    }

    /**
     * Chrome's own network error page ({@code <body class="neterror">}) shown in place of the product
     * page, as on 2026-12-20 with {@code ERR_CERT_VERIFIER_CHANGED}: no Zara markup and no embedded data.
     */
    public static WebDriver chromeErrorPage(final String errorCode) {
        return mock(WebDriver.class, withSettings()
                .extraInterfaces(JavascriptExecutor.class)
                .defaultAnswer(invocation -> switch (invocation.getMethod().getName()) {
                    case "executeScript" -> script(invocation, null, errorCode);
                    case "findElements" -> List.of();
                    case "findElement" -> throw new NoSuchElementException(invocation.getArgument(0).toString());
                    default -> RETURNS_DEFAULTS.answer(invocation);
                }));
    }

    /**
     * Akamai's "Access Denied" page served to the browser in place of the product, as in every page dump
     * of 2026-12-24: it loads fast and fine, but has no Zara markup and no embedded data.
     */
    public static WebDriver accessDeniedPage() {
        return mock(WebDriver.class, withSettings()
                .extraInterfaces(JavascriptExecutor.class)
                .defaultAnswer(invocation -> switch (invocation.getMethod().getName()) {
                    case "executeScript" -> invocation.<String>getArgument(0).contains("edgesuite")
                            ? Boolean.TRUE : script(invocation, null, null);
                    case "findElements" -> List.of();
                    case "findElement" -> throw new NoSuchElementException(invocation.getArgument(0).toString());
                    default -> RETURNS_DEFAULTS.answer(invocation);
                }));
    }

    /**
     * What the splash page of the closed Montenegrin store said on 2026-12-25, an hour before the sale.
     */
    public static final String CLOSED_ANNOUNCEMENT = "SNIŽENJE U ZARI POČINJE DANAS ONLINE 20:00 PRODAVNICE 26.12.";

    /**
     * The splash page of a closed store ({@code <html id="CLOSE-PAGE">}): no Zara product markup and no
     * embedded data. Live, its text is drawn by a script shortly after the load, so it is missing from
     * the first {@code readsBeforeText} reads; a null announcement never appears.
     */
    public static WebDriver storeClosedPage(final String announcement, final int readsBeforeText) {
        final var reads = new AtomicInteger();
        return mock(WebDriver.class, withSettings()
                .extraInterfaces(JavascriptExecutor.class)
                .defaultAnswer(invocation -> switch (invocation.getMethod().getName()) {
                    case "executeScript" -> {
                        final String script = invocation.getArgument(0);
                        if (script.contains("CLOSE-PAGE")) {
                            yield Boolean.TRUE;
                        }
                        if (script.contains("aria-label")) {
                            yield reads.getAndIncrement() < readsBeforeText ? null : announcement;
                        }
                        yield script(invocation, null, null);
                    }
                    case "findElements" -> List.of();
                    case "findElement" -> throw new NoSuchElementException(invocation.getArgument(0).toString());
                    default -> RETURNS_DEFAULTS.answer(invocation);
                }));
    }

    /**
     * A page whose {@code driver.get} hits the page-load timeout, as on 2026-12-21 when Chrome answered
     * "Timed out receiving message from renderer" after the 20 s cap.
     */
    public static WebDriver timingOutPage() {
        return failingToLoad(new TimeoutException("timeout: Timed out receiving message from renderer: 17.919"));
    }

    /**
     * A page whose {@code driver.get} itself throws the given failure.
     */
    public static WebDriver failingToLoad(final WebDriverException failure) {
        return mock(WebDriver.class, withSettings()
                .extraInterfaces(JavascriptExecutor.class)
                .defaultAnswer(invocation -> switch (invocation.getMethod().getName()) {
                    case "get" -> throw failure;
                    case "executeScript" -> script(invocation, null, null);
                    case "findElements" -> List.of();
                    case "findElement" -> throw new NoSuchElementException(invocation.getArgument(0).toString());
                    default -> RETURNS_DEFAULTS.answer(invocation);
                }));
    }

    /**
     * The browser's Navigation Timing of the loaded document, as the page client's timing script returns
     * it: response start, DOM ready and load end in ms from navigation start, and the resource count.
     */
    static final List<Long> NAVIGATION_TIMING = List.of(312L, 2405L, 4118L, 187L);

    /**
     * The page's slowest resources as the page client's resource script describes them, slowest first.
     */
    static final List<String> SLOWEST_RESOURCES = List.of(
            "3120 ms from 410 ms script https://static.zara.net/stdstatic/6.12.0/js/chunk-vendor.js",
            "1874 ms from 520 ms fetch https://www.zara.com/me/en/products-details");

    private static Object script(final InvocationOnMock invocation, final String embeddedProductJson,
                                 final String networkError) {
        final String script = invocation.getArgument(0);
        if (script.contains("viewPayload")) {
            return embeddedProductJson;
        }
        if (script.contains("getEntriesByType('resource').slice()")) {
            return SLOWEST_RESOURCES;
        }
        if (script.contains("getEntriesByType")) {
            return NAVIGATION_TIMING;
        }
        if (script.contains("neterror")) {
            return networkError;
        }
        return script.contains("readyState") ? "complete" : null;
    }

    private static boolean matches(final InvocationOnMock invocation, final String css) {
        return invocation.getArgument(0, By.class).toString().contains(css);
    }

    private static WebElement sizeRow(final ZaraProperties.Selectors selectors, final String label,
                                      final String qaAction) {
        final var labelElement = element(Map.of(), label);
        final var button = element(Map.of("data-qa-action", qaAction), "");
        return mock(WebElement.class, invocation -> {
            if ("findElement".equals(invocation.getMethod().getName())) {
                return matches(invocation, selectors.getSizeLabel()) ? labelElement : button;
            }
            return RETURNS_DEFAULTS.answer(invocation);
        });
    }

    private static WebElement element(final Map<String, String> attributes, final String text) {
        return element(attributes, text, new AtomicInteger());
    }

    private static WebElement element(final Map<String, String> attributes, final String text,
                                      final AtomicInteger clicks) {
        return mock(WebElement.class, invocation -> switch (invocation.getMethod().getName()) {
            case "getAttribute", "getDomAttribute" -> attributes.get(invocation.<String>getArgument(0));
            case "isEnabled", "isDisplayed" -> true;
            case "getText" -> text;
            case "click" -> {
                clicks.incrementAndGet();
                yield null;
            }
            default -> RETURNS_DEFAULTS.answer(invocation);
        });
    }
}
