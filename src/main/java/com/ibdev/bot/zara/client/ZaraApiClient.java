package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.client.ProductJsonParser.ColorMatch;
import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.util.ProductLinks;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import static com.ibdev.bot.zara.client.ClothingSizes.WHOLE;

/**
 * The fast JSON path: the product page's own JSON, {@code <product page>?ajax=true} — the request
 * zara.com's front end makes on in-site navigation, answered with the same product object the page
 * embeds as {@code viewPayload.product}. It replaced the {@code products-details} endpoint, which
 * Akamai has refused since 2026-12 to any client without its page-script cookies. Fetching, block
 * detection and the URL live here; the parsing lives in {@link ProductJsonParser}, shared with the
 * Selenium path.
 *
 * @author i.bogatskii
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class ZaraApiClient {

    /**
     * A product page path under a store, e.g. "/me/en/lace-midi-dress-p08613999.html".
     */
    private static final Pattern PRODUCT_PAGE_PATH = Pattern.compile("^/[a-z]{2}/[a-z]{2}/[^/]+\\.html$");

    private static final Pattern COLOR_ID = Pattern.compile("^\\d+$");

    /**
     * Substrings that only an Akamai bot-challenge page contains, never the product JSON.
     */
    private static final List<String> CHALLENGE_MARKERS = List.of("bm-verify", "/_sec/verify");

    private final RestClient zaraRestClient;
    private final ZaraProperties properties;
    private final ProductJsonParser parser = new ProductJsonParser();
    private final AtomicLong cacheBustSeq = new AtomicLong(System.currentTimeMillis());

    /**
     * Live snapshot: size availability (size → inStock, plus WHOLE "*" → whether any
     * size is in stock) and the current price. The contract matches
     * ZaraPageClient.checkSizesAvailability. A product taken off sale (HTTP 410) is wholly
     * unavailable — {@code {"*": false}}, like the Selenium "product unavailable" page.
     */
    public ProductSnapshot checkSizesAvailability(final String link) {
        final var endpoint = buildEndpoint(link);
        if (endpoint == null) {
            return null;
        }
        final var body = fetchWithRetry(endpoint);
        if (body.isEmpty()) {
            return new ProductSnapshot(Map.of(WHOLE.getSize(), false), null);
        }
        return this.parser.toSnapshot(matchFromBody(body.get(), colorProductId(link)));
    }

    /**
     * Product card. The convention matches ZaraPageClient.loadProductCard:
     * sizeDetails carries the FULL size lineup, each with its real availability
     * (sizeAvailability=true means in stock), so the user can pick any size to track.
     * A product taken off sale has no card.
     */
    public ProductCard loadProductCard(final String link) {
        final var endpoint = buildEndpoint(link);
        if (endpoint == null) {
            return null;
        }
        final var body = fetchWithRetry(endpoint);
        if (body.isEmpty()) {
            return null;
        }
        return this.parser.toCard(matchFromBody(body.get(), colorProductId(link)), link);
    }

    /**
     * The product page JSON URL: always on www.zara.com with only the link's path and color, so a link
     * to another host never makes the bot fetch it; null when the link is not a store product page. The
     * color ({@code v1}) matters: without it Zara answers with the product's default color. A unique
     * cache-bust param (when {@code api.cache-bust} is on) keeps Akamai's edge cache from serving stale
     * availability — the fix for late restock alerts. The seq is seeded from wall-clock so it stays
     * unique across restarts too.
     */
    String buildEndpoint(final String link) {
        final var path = URI.create(link).getPath();
        if (path == null || !PRODUCT_PAGE_PATH.matcher(path).matches()) {
            log.info("Link {} is not a Zara store product page, Zara API not applicable.", link);
            return null;
        }
        final var color = colorProductId(link);
        final var colorParam = color != null && COLOR_ID.matcher(color).matches() ? "v1=" + color + "&" : "";
        final var endpoint = "https://www.zara.com" + path + "?" + colorParam + "ajax=true";
        if (this.properties.getApi().isCacheBust()) {
            return endpoint + "&_=" + this.cacheBustSeq.incrementAndGet();
        }
        return endpoint;
    }

    /**
     * Finds the linked color in a raw product page JSON body. An Akamai challenge page served with
     * HTTP 200 is reported as a block before any JSON parsing; a body without a product (Zara's ajax
     * redirect, {@code {"location": ...}}) yields null.
     */
    ColorMatch matchFromBody(final String body, final String colorProductId) {
        requireNotChallenge(body);
        final var root = this.parser.readProduct(body);
        final var product = root == null ? null : root.get("product");
        if (product == null || !product.isObject()) {
            log.info("Zara product page JSON has no product (redirect: {}).",
                    root == null ? null : root.path("location").asString());
            return null;
        }
        return this.parser.matchColor(product, colorProductId);
    }

    private static String colorProductId(final String link) {
        return ProductLinks.colorProductId(URI.create(link));
    }

    /**
     * Akamai answers a suspected bot with HTTP 200 and a small HTML page that runs a challenge script
     * instead of the JSON. Its known markers are the {@code bm-verify} form and the {@code /_sec/verify}
     * script; seeing either means the request was blocked, not that the payload is malformed.
     */
    private static void requireNotChallenge(final String body) {
        if (body == null) {
            return;
        }
        for (final var marker : CHALLENGE_MARKERS) {
            if (body.contains(marker)) {
                throw new ZaraBlockedException("Zara API blocked: Akamai challenge page (" + marker
                        + ") instead of JSON");
            }
        }
    }

    /**
     * The response body, or empty only when Zara answers 410 Gone (the product was taken off sale — a
     * definite answer, never retried); a 2xx without a body reads as "" so it is "no data", never
     * mistaken for a sold-out product. A single transient network failure must not drop the request
     * into the heavy Selenium fallback, so it is retried once. A 403 is Akamai refusing this client, not
     * a transient failure: retrying it only doubles the cost of the block, so it surfaces at once as
     * {@link ZaraBlockedException}.
     */
    private Optional<String> fetchWithRetry(final String endpoint) {
        RestClientException lastFailure = null;

        for (var attempt = 1; attempt <= 2; attempt++) {
            try {
                return Optional.of(Objects.requireNonNullElse(this.zaraRestClient.get()
                        .uri(endpoint)
                        .retrieve()
                        .body(String.class), ""));
            } catch (final HttpClientErrorException.Forbidden e) {
                throw new ZaraBlockedException("Zara API blocked: HTTP 403");
            } catch (final HttpClientErrorException.Gone e) {
                log.info("Zara product page {} is gone (HTTP 410): taken off sale.", endpoint);
                return Optional.empty();
            } catch (final RestClientException e) {
                lastFailure = e;
                log.info("Zara API attempt {} failed: {}", attempt, e.getMessage());

                try {
                    Thread.sleep(300);
                } catch (final InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        throw lastFailure;
    }
}
