package com.ibdev.bot.zara.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.ibdev.bot.zara.client.ClothingSizes.WHOLE;
import static com.ibdev.bot.zara.util.ProductLinks.extractProductId;

/**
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

    private static final String LOW_ON_STOCK = "low_on_stock";

    /**
     * low_on_stock still means the item can be bought (but flagged separately — see lowStockSizes).
     */
    private static final Set<String> IN_STOCK_VALUES = Set.of("in_stock", LOW_ON_STOCK);

    /**
     * Substrings that only an Akamai bot-challenge page contains, never the products-details JSON.
     */
    private static final List<String> CHALLENGE_MARKERS = List.of("bm-verify", "/_sec/verify");

    private final RestClient zaraRestClient;
    private final com.ibdev.bot.zara.config.ZaraProperties properties;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final java.util.concurrent.atomic.AtomicLong cacheBustSeq =
            new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());

    /**
     * Live snapshot: size availability (size → inStock, plus WHOLE "*" → whether any
     * size is in stock) and the current price. The contract matches
     * ZaraPageClient.checkSizesAvailability.
     */
    public ProductSnapshot checkSizesAvailability(final String link) {
        return toSnapshot(findColor(link));
    }

    /**
     * Builds the availability snapshot from a matched color node — the pure parse step, separated from
     * fetching so it can be exercised offline against a saved JSON fixture (see ZaraApiClientParsingTest).
     */
    ProductSnapshot toSnapshot(final ColorMatch match) {
        if (match == null) {
            return null;
        }

        final var sizes = match.color().path("sizes");
        if (!sizes.isArray() || sizes.isEmpty()) {
            return null;
        }

        final var state = new LinkedHashMap<String, Boolean>();
        final var lowStock = new LinkedHashSet<String>();
        var anyInStock = false;

        for (final JsonNode size : sizes) {
            final var name = sizeName(size);
            if (name == null) {
                continue;
            }

            final var availability = size.path("availability").asString();
            final var inStock = IN_STOCK_VALUES.contains(availability);
            state.put(name, inStock);
            anyInStock |= inStock;
            if (LOW_ON_STOCK.equals(availability)) {
                lowStock.add(name);
            }
        }

        if (state.isEmpty()) {
            return null;
        }

        state.put(WHOLE.getSize(), anyInStock);
        return new ProductSnapshot(state, parsePrice(match.color()), lowStock);
    }

    /**
     * Product card. The convention matches ZaraPageClient.loadProductCard:
     * sizeDetails carries the FULL size lineup, each with its real availability
     * (sizeAvailability=true means in stock), so the user can pick any size to track.
     */
    public ProductCard loadProductCard(final String link) {
        return toCard(findColor(link), link);
    }

    /**
     * Builds the product card from a matched color node — the pure parse step, separated from fetching
     * so it can be exercised offline against a saved JSON fixture (see ZaraApiClientParsingTest).
     */
    ProductCard toCard(final ColorMatch match, final String link) {
        if (match == null) {
            return null;
        }

        final var sizes = match.color().path("sizes");
        if (!sizes.isArray() || sizes.isEmpty()) {
            return null;
        }

        final var sizeDetails = new ArrayList<SizeInfo>();
        for (final JsonNode size : sizes) {
            final var name = sizeName(size);
            if (name != null) {
                sizeDetails.add(new SizeInfo(name, isInStock(size)));
            }
        }

        final var dto = new ProductCard();
        dto.setProductKey(extractProductId(link));
        dto.setLink(link);
        dto.setName(match.productName());
        dto.setSizeDetails(sizeDetails);
        dto.setPrice(parsePrice(match.color()));
        return dto;
    }

    /**
     * Current price from the color node: price is already in minor units,
     * the currency/exponent live under pricing.price.currency. Returns null
     * if the price is missing — price tracking is best-effort, never fatal.
     */
    private PriceInfo parsePrice(final JsonNode color) {
        final var amount = color.path("price");
        if (!amount.isNumber()) {
            return null;
        }

        final var currency = color.path("pricing").path("price").path("currency");
        final var code = currency.path("code").asString();
        final var exponent = currency.path("exponent").asInt(-2);

        return new PriceInfo(amount.asLong(), (code == null || code.isBlank()) ? null : code, -exponent);
    }

    record ColorMatch(String productName, JsonNode color) {
    }

    private ColorMatch findColor(final String link) {
        final var uri = URI.create(link);
        final var colorProductId = queryParam(uri, "v1");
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
     * Finds the color node whose productId matches within a raw response body — the pure parse step,
     * separated from fetching so it can be exercised offline against a saved JSON fixture. An Akamai
     * challenge page served with HTTP 200 is reported as a block before any JSON parsing.
     */
    ColorMatch matchFromBody(final String body, final String colorProductId) {
        requireNotChallenge(body);
        final var root = this.jsonMapper.readTree(body);
        if (root == null || !root.isArray() || root.isEmpty()) {
            log.info("Zara API returned no products for productId {}.", colorProductId);
            return null;
        }

        for (final JsonNode product : root) {
            for (final JsonNode color : product.path("detail").path("colors")) {
                if (colorProductId.equals(color.path("productId").asString())) {
                    return new ColorMatch(product.path("name").asString(), color);
                }
            }
        }

        log.info("Zara API response has no color with productId {}.", colorProductId);
        return null;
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

    private String sizeName(final JsonNode size) {
        final var name = size.path("name").asString();
        return (name == null || name.isBlank()) ? null : name.trim();
    }

    private boolean isInStock(final JsonNode size) {
        return IN_STOCK_VALUES.contains(size.path("availability").asString());
    }

    private String queryParam(final URI uri, final String param) {
        final var query = uri.getQuery();
        if (query == null) {
            return null;
        }

        for (final var pair : query.split("&")) {
            final var idx = pair.indexOf('=');
            if (idx > 0 && param.equals(pair.substring(0, idx))) {
                final var value = pair.substring(idx + 1);
                return value.isBlank() ? null : value;
            }
        }
        return null;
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
