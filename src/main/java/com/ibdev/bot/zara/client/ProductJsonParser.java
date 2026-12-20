package com.ibdev.bot.zara.client;

import lombok.extern.log4j.Log4j2;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;

import static com.ibdev.bot.zara.client.ClothingSizes.WHOLE;
import static com.ibdev.bot.zara.util.ProductLinks.extractProductId;

/**
 * Parses Zara's product JSON into the bot's model. Both sources speak the same shape: the
 * {@code products-details} API returns an array of products, and every product page embeds one such
 * product as {@code window.zara.viewPayload.product}; each carries {@code name} and
 * {@code detail.colors[]} with {@code productId}, {@code sizes[].availability}, {@code price} and
 * {@code pricing.price.currency}. Pure (no I/O), so it is exercised offline against saved responses.
 *
 * @author i.bogatskii
 */
@Log4j2
final class ProductJsonParser {

    private static final String LOW_ON_STOCK = "low_on_stock";

    /**
     * low_on_stock still means the item can be bought (but flagged separately — see lowStockSizes).
     */
    private static final Set<String> IN_STOCK_VALUES = Set.of("in_stock", LOW_ON_STOCK);

    /**
     * Not buyable yet but announced as coming: out of stock for monitoring, «скоро в продаже» on the card.
     */
    private static final Set<String> COMING_SOON_VALUES = Set.of("back_soon", "coming_soon");

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    record ColorMatch(String productName, JsonNode color) {
    }

    /**
     * Finds the color whose productId matches within a {@code products-details} response body (an
     * array of products).
     */
    ColorMatch matchFromBody(final String body, final String colorProductId) {
        final var root = this.jsonMapper.readTree(body);
        if (root == null || !root.isArray() || root.isEmpty()) {
            log.info("Zara API returned no products for productId {}.", colorProductId);
            return null;
        }

        for (final JsonNode product : root) {
            final var match = matchColor(product, colorProductId);
            if (match != null) {
                return match;
            }
        }

        log.info("Zara API response has no color with productId {}.", colorProductId);
        return null;
    }

    /**
     * Finds the color of one product object by productId; with no productId (a link without
     * {@code v1}) only a single-color product is unambiguous.
     */
    ColorMatch matchColor(final JsonNode product, final String colorProductId) {
        final var colors = product.path("detail").path("colors");
        if (colorProductId == null) {
            return colors.isArray() && colors.size() == 1
                    ? new ColorMatch(product.path("name").asString(), colors.get(0))
                    : null;
        }
        for (final JsonNode color : colors) {
            if (colorProductId.equals(color.path("productId").asString())) {
                return new ColorMatch(product.path("name").asString(), color);
            }
        }
        return null;
    }

    /**
     * Parses one product object given as JSON text, e.g. the page's embedded viewPayload product.
     */
    JsonNode readProduct(final String json) {
        final var node = this.jsonMapper.readTree(json);
        return node == null || !node.isObject() ? null : node;
    }

    /**
     * Availability snapshot of a matched color: size → inStock, plus WHOLE "*" → whether any size is
     * in stock, the price and the low_on_stock sizes. Null when the color has no named sizes.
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
     * Product card of a matched color: the FULL size lineup, each with its real availability
     * (sizeAvailability=true means in stock), so the user can pick any size to track.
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
                final var availability = size.path("availability").asString();
                sizeDetails.add(new SizeInfo(name, IN_STOCK_VALUES.contains(availability),
                        COMING_SOON_VALUES.contains(availability)));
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

    private String sizeName(final JsonNode size) {
        final var name = size.path("name").asString();
        return (name == null || name.isBlank()) ? null : name.trim();
    }
}
