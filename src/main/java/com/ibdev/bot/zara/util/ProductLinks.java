package com.ibdev.bot.zara.util;

import java.net.URI;

/**
 * Zara link helpers: productKey is the "-p<digits>" segment of the URL,
 * the primary correlation key across the whole system (cache, subscriptions, DB).
 *
 * @author i.bogatskii
 */
public final class ProductLinks {

    private ProductLinks() {
    }

    public static String extractProductId(final String link) {
        try {
            final var path = URI.create(link).getPath();
            final var idx = path.lastIndexOf("-p");
            if (idx < 0) {
                return path;
            }

            final var rest = path.substring(idx + 2);
            final var dot = rest.indexOf('.');
            return dot > 0 ? rest.substring(0, dot) : rest;
        } catch (final Exception e) {
            return link;
        }
    }

    /**
     * The color's productId from the link's {@code v1} query param — what the products-details API
     * and the page's embedded product data key a color by. Null when the link has no non-blank v1.
     */
    public static String colorProductId(final URI uri) {
        final var query = uri.getQuery();
        if (query == null) {
            return null;
        }

        for (final var pair : query.split("&")) {
            final var idx = pair.indexOf('=');
            if (idx > 0 && "v1".equals(pair.substring(0, idx))) {
                final var value = pair.substring(idx + 1);
                return value.isBlank() ? null : value;
            }
        }
        return null;
    }
}
