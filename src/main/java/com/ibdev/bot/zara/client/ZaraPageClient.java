package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import lombok.extern.log4j.Log4j2;
import org.openqa.selenium.*;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.NoSuchElementException;

import static com.ibdev.bot.zara.client.ClothingSizes.WHOLE;
import static com.ibdev.bot.zara.util.ProductLinks.colorProductId;
import static com.ibdev.bot.zara.util.ProductLinks.extractProductId;
import static java.lang.Boolean.*;

/**
 * @author i.bogatskii
 */
@Log4j2
public class ZaraPageClient {

    /**
     * "17.97 EUR" / "1 797 RSD" → numeric group + currency-letters group.
     */
    private static final java.util.regex.Pattern PRICE_TEXT =
            java.util.regex.Pattern.compile("([\\d.,\\s]+)\\s*([A-Za-z]{2,4})?");

    /**
     * Serializes the page's embedded product in the browser, so only a string crosses the driver.
     */
    private static final String EMBEDDED_PRODUCT_SCRIPT = "var z = window.zara;"
            + " return z && z.viewPayload && z.viewPayload.product"
            + " ? JSON.stringify(z.viewPayload.product) : null;";

    /**
     * How long the sizes popup gets after an add-to-cart click before the click counts as lost and is
     * repeated. Live, the popup opens at once (0.0 s in 11 of 12 loads), and a lost click never opens it.
     */
    private static final Duration RECLICK_AFTER = Duration.ofSeconds(2);

    private static final int MAX_ADD_CLICKS = 3;

    /**
     * A page load at least this long also logs its slowest resources. A normal load in the Docker Chrome
     * takes 2.5–4 s (2026-12-21); the slow ones that stretched monitoring ticks took 10–20 s.
     */
    private static final Duration SLOW_LOAD = Duration.ofSeconds(5);

    /**
     * Chrome's network error page has {@code <body class="neterror">} and the code in {@code .error-code};
     * returns that code, or null on any other page.
     */
    private static final String NETWORK_ERROR_SCRIPT = "var b = document.body;"
            + " if (!b || !b.classList.contains('neterror')) { return null; }"
            + " var c = document.querySelector('.error-code');"
            + " return (c && c.textContent.trim()) || 'neterror';";

    /**
     * The code of a network failure in chromedriver's message, "unknown error: net::ERR_NAME_NOT_RESOLVED".
     */
    private static final java.util.regex.Pattern NETWORK_ERROR = java.util.regex.Pattern.compile("net::(ERR_[A-Z0-9_]+)");

    /**
     * Whether the document is Akamai's refusal page: the title "Access Denied" plus a reference link to
     * errors.edgesuite.net (all ten page dumps of 2026-12-24).
     */
    private static final String ACCESS_DENIED_SCRIPT = "return document.title === 'Access Denied'"
            + " && document.documentElement.innerHTML.indexOf('errors.edgesuite.net') >= 0;";

    /**
     * Whether the document is the splash page of a closed store: {@code <html id="CLOSE-PAGE">} with the
     * comment {@code itxErrorCode='Store_closed'} (2026-12-25, before the winter sale). Zara redirects
     * every product link to it, and both marks are there as soon as the page has loaded.
     */
    private static final String STORE_CLOSED_SCRIPT = "return document.documentElement.id === 'CLOSE-PAGE'"
            + " || document.documentElement.innerHTML.indexOf(\"itxErrorCode='Store_closed'\") >= 0;";

    /**
     * The splash page's text, usually with the opening time: it is drawn as a picture, and the words are
     * in the picture's {@code aria-label}. Null until the page's script has added it.
     */
    private static final String STORE_CLOSED_TEXT_SCRIPT =
            "var e = document.querySelector('[role=\"img\"][aria-label]');"
                    + " return e ? e.getAttribute('aria-label').trim() || null : null;";

    /**
     * How long to wait for the splash page's text. Live it was missing at the load event and there 4 s later.
     */
    private static final Duration STORE_CLOSED_TEXT_WAIT = Duration.ofSeconds(4);

    /**
     * The loaded document's Navigation Timing as [response start, DOM ready, load end, resource count],
     * whole ms from navigation start; null when the browser has no navigation entry.
     */
    private static final String NAVIGATION_TIMING_SCRIPT = "var n = performance.getEntriesByType('navigation')[0];"
            + " if (!n) { return null; }"
            + " return [Math.round(n.responseStart), Math.round(n.domContentLoadedEventEnd),"
            + " Math.round(n.loadEventEnd), performance.getEntriesByType('resource').length];";

    private static final int SLOWEST_RESOURCES_SHOWN = 5;

    /**
     * The page's slowest resources, slowest first, each as "duration ms from start ms type url" with the
     * URL's query dropped; the count comes in as the script argument.
     */
    private static final String SLOWEST_RESOURCES_SCRIPT = "return performance.getEntriesByType('resource').slice()"
            + ".sort(function (a, b) { return b.duration - a.duration; })"
            + ".slice(0, arguments[0])"
            + ".map(function (r) { return Math.round(r.duration) + ' ms from ' + Math.round(r.startTime)"
            + " + ' ms ' + r.initiatorType + ' ' + r.name.split('?')[0]; });";

    private final WebDriver webDriver;
    private final WebDriverWait webDriverWait;
    private final Duration reclickAfter;
    private final Duration slowLoad;
    private final ProductJsonParser parser = new ProductJsonParser();

    private final By productName;
    private final By addToCart;
    private final By viewSimilar;
    private final By sizeRow;
    private final By sizeLabel;
    private final By sizeButton;
    private final By cookieAccept;
    private final By priceCurrent;

    /**
     * In-stock marker within the size button's data-qa-action (e.g. "size-in-stock").
     */
    private final String inStockMarker;

    /**
     * Selectors come from configuration ({@code zara.selectors.*}) so a Zara DOM change can be
     * hotfixed via env/yaml without recompiling; the defaults match the last-known-good markup.
     */
    public ZaraPageClient(final WebDriver webDriver, final WebDriverWait webDriverWait,
                          final ZaraProperties.Selectors selectors) {
        this(webDriver, webDriverWait, selectors, RECLICK_AFTER, SLOW_LOAD);
    }

    ZaraPageClient(final WebDriver webDriver, final WebDriverWait webDriverWait,
                   final ZaraProperties.Selectors selectors, final Duration reclickAfter) {
        this(webDriver, webDriverWait, selectors, reclickAfter, SLOW_LOAD);
    }

    ZaraPageClient(final WebDriver webDriver, final WebDriverWait webDriverWait,
                   final ZaraProperties.Selectors selectors, final Duration reclickAfter,
                   final Duration slowLoad) {
        this.reclickAfter = reclickAfter;
        this.slowLoad = slowLoad;
        this.webDriver = webDriver;
        this.webDriverWait = webDriverWait;
        this.productName = By.cssSelector(selectors.getProductName());
        this.addToCart = By.cssSelector(selectors.getAddToCart());
        this.viewSimilar = By.cssSelector(selectors.getViewSimilar());
        this.sizeRow = By.cssSelector(selectors.getSizeRow());
        this.sizeLabel = By.cssSelector(selectors.getSizeLabel());
        this.sizeButton = By.cssSelector(selectors.getSizeButton());
        this.cookieAccept = By.cssSelector(selectors.getCookieAccept());
        this.priceCurrent = By.cssSelector(selectors.getPriceCurrent());
        this.inStockMarker = selectors.getInStockMarker();
    }

    /**
     * The product card: from the page's embedded product data when it has the linked color, otherwise
     * from the DOM. The "product unavailable" page keeps its WHOLE sentinel either way.
     */
    public ProductCard loadProductCard(final String link) {
        open(link);

        if (!isProductUnavailable()) {
            final var embedded = this.parser.toCard(readEmbeddedColor(link), link);
            if (embedded != null) {
                return embedded;
            }
        }

        final var dto = new ProductCard();
        dto.setName(readProductName());
        dto.setProductKey(extractProductId(link));
        dto.setLink(link);

        if (isProductUnavailable()) {
            dto.setSizeDetails(List.of(new SizeInfo(WHOLE.getSize(), false)));
            return dto;
        }

        waitPageLoaded();
        acceptCookiesIfPresent();

        dto.setPrice(readPrice());
        openSizesPopup();

        dto.setSizeDetails(readAllSizeDetails());

        return dto;
    }

    /**
     * Live availability: from the page's embedded product data (exact sizes, price and low_on_stock,
     * no clicking), falling back to the CSS selectors when that data is missing or has no linked color.
     */
    public ProductSnapshot checkSizesAvailability(final String link) {
        open(link);

        if (isProductUnavailable()) {
            return new ProductSnapshot(Map.of(WHOLE.getSize(), false), null);
        }

        final var embedded = this.parser.toSnapshot(readEmbeddedColor(link));
        if (embedded != null) {
            return embedded;
        }
        return readSizesFromDom(link);
    }

    /**
     * Availability from the CSS selectors only, ignoring the embedded data — what {@code SelectorCanary}
     * checks, so a selector breakage stays visible even while the embedded data hides it.
     */
    public ProductSnapshot checkSizesAvailabilityViaDom(final String link) {
        open(link);

        if (isProductUnavailable()) {
            return new ProductSnapshot(Map.of(WHOLE.getSize(), false), null);
        }
        return readSizesFromDom(link);
    }

    /**
     * Availability from the embedded product data of the page already loaded in this driver (no
     * navigation), or null when the page carries none for the link's color. {@code SelectorCanary} reads
     * it right after the DOM check to get a reference from the same page when the API is blocked.
     */
    public ProductSnapshot embeddedSnapshot(final String link) {
        return this.parser.toSnapshot(readEmbeddedColor(link));
    }

    /**
     * Every product page embeds its product as {@code window.zara.viewPayload.product}, the same shape
     * as one products-details API item; Zara pages carry no JSON-LD. Returns the linked color of it, or
     * null when the data is absent, unparsable or lacks that color — the caller then reads the DOM.
     */
    private ProductJsonParser.ColorMatch readEmbeddedColor(final String link) {
        try {
            final var raw = ((JavascriptExecutor) this.webDriver).executeScript(EMBEDDED_PRODUCT_SCRIPT);
            if (!(raw instanceof String json)) {
                log.info("No embedded product data on {}, reading the DOM.", link);
                return null;
            }
            final var product = this.parser.readProduct(json);
            final var match = product == null ? null
                    : this.parser.matchColor(product, colorProductId(URI.create(link)));
            if (match == null) {
                log.info("Embedded product data on {} has no linked color, reading the DOM.", link);
            }
            return match;
        } catch (final Exception e) {
            log.info("Embedded product data on {} unreadable ({}), reading the DOM.", link, e.getMessage());
            return null;
        }
    }

    private ProductSnapshot readSizesFromDom(final String link) {
        waitPageLoaded();
        acceptCookiesIfPresent();

        final var price = readPrice();
        openSizesPopup();

        final var sizeLis = this.webDriver.findElements(sizeRow);

        if (sizeLis.isEmpty()) {
            PageDumper.dump(this.webDriver, "no-size-rows");
            throw new ZaraParsingException(
                    "Sizes popup opened but no rows matched the size selector. Page: " + link
            );
        }

        final var state = new LinkedHashMap<String, Boolean>(sizeLis.size());
        var anyInStock = false;

        for (final var li : sizeLis) {
            try {
                final var label = li.findElement(sizeLabel).getText().trim();
                final var inStock = isInStock(li.findElement(sizeButton));
                state.put(label, inStock);
                if (inStock) {
                    anyInStock = true;
                }
            } catch (final org.openqa.selenium.NoSuchElementException e) {
                PageDumper.dump(this.webDriver, "size-row-selectors");
                throw new ZaraParsingException(
                        "Size row doesn't match label/button selectors. Page: " + link, e
                );
            }
        }

        state.put(WHOLE.getSize(), anyInStock);

        return new ProductSnapshot(state, price);
    }

    /**
     * Best-effort current price. Price tracking is a sales nicety, not core
     * monitoring, so any miss returns null instead of throwing — the API path is
     * the reliable price source; this only matters when Selenium is the fallback.
     */
    private PriceInfo readPrice() {
        try {
            final var elements = this.webDriver.findElements(priceCurrent);
            if (elements.isEmpty()) {
                return null;
            }
            return parsePriceText(elements.getFirst().getText());
        } catch (final Exception e) {
            return null;
        }
    }

    private PriceInfo parsePriceText(final String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }

        final var matcher = PRICE_TEXT.matcher(raw.trim());
        if (!matcher.find()) {
            return null;
        }

        final var number = matcher.group(1).replaceAll("\\s", "");
        final var currency = matcher.group(2);

        final var separator = Math.max(number.lastIndexOf('.'), number.lastIndexOf(','));
        final var fractionDigits = separator < 0 ? 0 : number.length() - separator - 1;
        final var digitsOnly = number.replaceAll("[.,]", "");
        if (digitsOnly.isEmpty()) {
            return null;
        }

        return new PriceInfo(Long.parseLong(digitsOnly), currency == null ? null : currency.toUpperCase(), fractionDigits);
    }


    private boolean isProductUnavailable() {
        return !this.webDriver.findElements(viewSimilar).isEmpty()
                && this.webDriver.findElements(addToCart).isEmpty();
    }

    private void acceptCookiesIfPresent() {
        try {
            final var cookiesBtn = webDriver.findElement(cookieAccept);

            if (cookiesBtn.isDisplayed()) {
                cookiesBtn.click();
            }

        } catch (Exception ignored) {
        }
    }

    private void waitPageLoaded() {
        this.webDriverWait.until(driver ->
                Objects.equals(((JavascriptExecutor) driver)
                        .executeScript("return document.readyState"), "complete")
        );
    }

    /**
     * Clicks add-to-cart and waits for the size rows. A click that lands before the page's scripts are
     * ready is silently dropped (about one load in ten in the Docker Chrome on 2026-12-20; a second
     * click opened the popup at once), so when the rows have not appeared {@link #reclickAfter} after a
     * click, the button is clicked again, up to {@link #MAX_ADD_CLICKS} clicks within the usual wait.
     */
    private void openSizesPopup() {
        try {
            final var addButton = this.webDriverWait.until(driver -> {
                try {
                    final var btn = driver.findElement(addToCart);
                    return btn.isDisplayed() ? btn : null;
                } catch (final NoSuchElementException e) {
                    return null;
                }
            });

            this.webDriverWait.until(driver -> addButton.isEnabled());

            clickAddToCart(addButton);
            final var clicks = new int[]{1};
            final var lastClick = new long[]{System.nanoTime()};
            this.webDriverWait.until(driver -> {
                if (!driver.findElements(sizeRow).isEmpty()) {
                    return true;
                }
                if (clicks[0] < MAX_ADD_CLICKS && System.nanoTime() - lastClick[0] >= this.reclickAfter.toNanos()) {
                    log.info("Sizes popup did not open after add-to-cart click {}, clicking again.", clicks[0]);
                    clickAddToCart(addButton);
                    clicks[0]++;
                    lastClick[0] = System.nanoTime();
                }
                return false;
            });
        } catch (final org.openqa.selenium.TimeoutException e) {
            PageDumper.dump(this.webDriver, "no-add-to-cart");
            throw new ZaraParsingException(
                    "Add-to-cart button or size list did not appear in time — selectors may be outdated.", e
            );
        }
    }

    private void clickAddToCart(final WebElement addButton) {
        try {
            addButton.click();
        } catch (final ElementClickInterceptedException | StaleElementReferenceException e) {
            ((JavascriptExecutor) this.webDriver).executeScript("arguments[0].click();", addButton);
        }
    }

    /**
     * Opens the link and fails with {@link ZaraPageLoadException} when the page did not load: the
     * page-load cap was hit ("Timed out receiving message from renderer", 2026-12-21), the driver reported
     * a network error ({@code net::ERR_NAME_NOT_RESOLVED}) or the browser shows its own network error page
     * ({@code <body class="neterror">}, e.g. {@code ERR_CERT_VERIFIER_CHANGED}); with
     * {@link ZaraBlockedException} when Akamai served its "Access Denied" page instead; with
     * {@link ZaraStoreClosedException} when Zara closed the store and shows a splash page. Otherwise the
     * missing Zara markup would read as outdated selectors and alert the operator. Every load is logged
     * with its stages (see {@link #logLoaded}).
     */
    private void open(final String link) {
        final var started = System.nanoTime();
        try {
            this.webDriver.get(link);
        } catch (final TimeoutException e) {
            final var elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis();
            log.warn("Page load timed out after {} ms: {}", elapsed, link);
            throw new ZaraPageLoadException("Browser could not load " + link + ": page load timed out after "
                    + elapsed + " ms", e);
        } catch (final WebDriverException e) {
            final var networkError = NETWORK_ERROR.matcher(Objects.requireNonNullElse(e.getMessage(), ""));
            if (!networkError.find()) {
                throw e;
            }
            log.warn("Page load failed with {}: {}", networkError.group(1), link);
            throw new ZaraPageLoadException("Browser could not load " + link + ": " + networkError.group(1), e);
        }
        final var elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis();
        final var error = ((JavascriptExecutor) this.webDriver).executeScript(NETWORK_ERROR_SCRIPT);
        if (error instanceof String code) {
            log.warn("Page load failed after {} ms with {}: {}", elapsed, code, link);
            throw new ZaraPageLoadException("Browser could not load " + link + ": " + code);
        }
        if (Boolean.TRUE.equals(((JavascriptExecutor) this.webDriver).executeScript(ACCESS_DENIED_SCRIPT))) {
            log.warn("Akamai refused the browser (Access Denied page) after {} ms: {}", elapsed, link);
            throw new ZaraBlockedException("Akamai answered the browser with its Access Denied page");
        }
        if (Boolean.TRUE.equals(((JavascriptExecutor) this.webDriver).executeScript(STORE_CLOSED_SCRIPT))) {
            final var announcement = readStoreClosedText();
            log.warn("Zara closed the store, splash page instead of {}: {}", link, announcement);
            throw new ZaraStoreClosedException(announcement);
        }
        logLoaded(link, elapsed);
        if (elapsed >= this.slowLoad.toMillis()) {
            logSlowestResources(link, elapsed);
        }
    }

    /**
     * The splash page's text, or null when it has not appeared in {@link #STORE_CLOSED_TEXT_WAIT}: the
     * text only words the alert, the store is closed either way.
     */
    private String readStoreClosedText() {
        try {
            return new WebDriverWait(this.webDriver, STORE_CLOSED_TEXT_WAIT).until(driver ->
                    ((JavascriptExecutor) driver).executeScript(STORE_CLOSED_TEXT_SCRIPT) instanceof String text
                            ? text : null);
        } catch (final WebDriverException e) {
            log.debug("The closed store's page has no text: {}", e.getMessage());
            return null;
        }
    }

    /**
     * For a slow load: the page's {@link #SLOWEST_RESOURCES_SHOWN} slowest resources from Resource Timing —
     * duration, start (ms from navigation start), type and URL without the query — so the log shows
     * which script or request held the page up.
     */
    private void logSlowestResources(final String link, final long elapsed) {
        try {
            final var slowest = ((JavascriptExecutor) this.webDriver)
                    .executeScript(SLOWEST_RESOURCES_SCRIPT, SLOWEST_RESOURCES_SHOWN);
            if (slowest instanceof List<?> lines && !lines.isEmpty()) {
                log.info("Slowest resources of {} (loaded in {} ms): {}", link, elapsed,
                        String.join("; ", lines.stream().map(String::valueOf).toList()));
            }
        } catch (final Exception e) {
            log.debug("Resource Timing unreadable on {}: {}", link, e.getMessage());
        }
    }

    /**
     * One line per page load: the wall time of {@code driver.get} plus the document's own Navigation
     * Timing — server response start, DOM ready, load end (ms from navigation start) and how many
     * resources it fetched. A wall time well above the load end means the time went elsewhere: the
     * driver round-trip, or a reload (an Akamai challenge page reloads itself into the product page).
     */
    private void logLoaded(final String link, final long elapsed) {
        try {
            final var timing = ((JavascriptExecutor) this.webDriver).executeScript(NAVIGATION_TIMING_SCRIPT);
            if (timing instanceof List<?> values && values.size() == 4) {
                log.info("Page loaded in {} ms (response {} ms, DOM ready {} ms, load {} ms, {} resources): {}",
                        elapsed, values.get(0), values.get(1), values.get(2), values.get(3), link);
                return;
            }
        } catch (final Exception e) {
            log.debug("Navigation Timing unreadable on {}: {}", link, e.getMessage());
        }
        log.info("Page loaded in {} ms (no Navigation Timing): {}", elapsed, link);
    }

    /**
     * The FULL size lineup with real availability (in-stock sizes included), so the user
     * can pick any size to track — not just the out-of-stock ones.
     */
    private List<SizeInfo> readAllSizeDetails() {
        final var sizeLis = this.webDriver.findElements(sizeRow);
        final var result = new ArrayList<SizeInfo>();

        for (final var li : sizeLis) {
            final var label = li.findElement(sizeLabel).getText().trim();
            final var inStock = isInStock(li.findElement(sizeButton));
            result.add(new SizeInfo(label, inStock));
        }

        return result;
    }

    private boolean isInStock(final WebElement sizeButton) {
        final var qaAction = sizeButton.getAttribute("data-qa-action");
        final var inStock = qaAction != null && qaAction.contains(inStockMarker);

        final var ariaDisabled = sizeButton.getAttribute("aria-disabled");
        if (TRUE.toString().equalsIgnoreCase(ariaDisabled) || !sizeButton.isEnabled()) {
            return false;
        }

        return inStock;
    }

    private String readProductName() {
        return this.webDriverWait
                .until(ExpectedConditions.visibilityOfElementLocated(productName))
                .getText()
                .trim()
                .replaceAll("\\s+", " ");
    }
}
