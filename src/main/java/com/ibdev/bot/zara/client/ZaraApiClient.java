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
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Zara's own {@code products-details} JSON endpoint: fetching, block detection and the URL; the
 * parsing itself lives in {@link ProductJsonParser}, shared with the Selenium path.
 *
 * @author i.bogatskii
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class ZaraApiClient {

    /**
     * Store region/language from the link path, e.g. "/me/en/".
     */
    private static final Pattern STORE_PATH = Pattern.compile("^(/[a-z]{2}/[a-z]{2}/)");

    /**
     * Substrings that only an Akamai bot-challenge page contains, never the products-details JSON.
     */
    private static final List<String> CHALLENGE_MARKERS = List.of("bm-verify", "/_sec/verify");

    private final RestClient zaraRestClient;
    private final ZaraProperties properties;
    private final ProductJsonParser parser = new ProductJsonParser();
    private final AtomicLong cacheBustSeq = new AtomicLong(System.currentTimeMillis());

    /**
     * Live snapshot: size availability (size → inStock, plus WHOLE "*" → whether any
     * size is in stock) and the current price. The contract matches
     * ZaraPageClient.checkSizesAvailability.
     */
    public ProductSnapshot checkSizesAvailability(final String link) {
        return this.parser.toSnapshot(findColor(link));
    }

    /**
     * Product card. The convention matches ZaraPageClient.loadProductCard:
     * sizeDetails carries the FULL size lineup, each with its real availability
     * (sizeAvailability=true means in stock), so the user can pick any size to track.
     */
    public ProductCard loadProductCard(final String link) {
        return this.parser.toCard(findColor(link), link);
    }

    private ColorMatch findColor(final String link) {
        final var uri = URI.create(link);
        final var colorProductId = ProductLinks.colorProductId(uri);
        final var storePath = storePath(uri);
        if (colorProductId == null || storePath == null) {
            log.info("Link {} has no v1/store path, Zara API not applicable.", link);
            return null;
        }

        return matchFromBody(fetchWithRetry(buildEndpoint(storePath, colorProductId)), colorProductId);
    }

    /**
     * Builds the products-details URL, appending a unique cache-bust param (when {@code api.cache-bust}
     * is on) so Akamai returns fresh availability instead of its ~9 min edge cache — the fix for late
     * restock alerts. The seq is seeded from wall-clock so it stays unique across restarts too.
     */
    String buildEndpoint(final String storePath, final String colorProductId) {
        final var endpoint = "https://www.zara.com" + storePath
                + "products-details?productIds=" + colorProductId + "&ajax=true";
        if (this.properties.getApi().isCacheBust()) {
            return endpoint + "&_=" + this.cacheBustSeq.incrementAndGet();
        }
        return endpoint;
    }

    /**
     * Finds the color node whose productId matches within a raw response body. An Akamai challenge
     * page served with HTTP 200 is reported as a block before any JSON parsing.
     */
    ColorMatch matchFromBody(final String body, final String colorProductId) {
        requireNotChallenge(body);
        return this.parser.matchFromBody(body, colorProductId);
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
     * A single transient network failure must not drop the request into the heavy Selenium fallback.
     * A 403 is Akamai refusing this client, not a transient failure: retrying it only doubles the cost
     * of the block, so it surfaces at once as {@link ZaraBlockedException}.
     */
    private String fetchWithRetry(final String endpoint) {
        RestClientException lastFailure = null;

        for (var attempt = 1; attempt <= 2; attempt++) {
            try {
                return this.zaraRestClient.get()
                        .uri(endpoint)
                        .retrieve()
                        .body(String.class);
            } catch (final HttpClientErrorException.Forbidden e) {
                throw new ZaraBlockedException("Zara API blocked: HTTP 403");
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

    private String storePath(final URI uri) {
        final var path = uri.getPath();
        if (path == null) {
            return null;
        }

        final var matcher = STORE_PATH.matcher(path);
        return matcher.find() ? matcher.group(1) : null;
    }
}
