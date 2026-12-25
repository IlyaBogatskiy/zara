package com.ibdev.bot.zara.client;

/**
 * Zara's edge (Akamai) refused the request. On the JSON path that is an HTTP 403, or an HTTP 200 that
 * carries a bot-challenge page instead of the JSON: a block, not a transient failure, so it is never
 * retried; the caller counts it as a failed API attempt, which trips the circuit breaker and falls back
 * to Selenium. In the browser it is the "Access Denied" page shown instead of the product, deliberately
 * not a {@link ZaraParsingException}: that one tells the operator that the selectors are outdated.
 *
 * @author i.bogatskii
 */
public class ZaraBlockedException extends RuntimeException {

    public ZaraBlockedException(final String message) {
        super(message);
    }
}
