package com.ibdev.bot.zara.client;

/**
 * Zara's edge (Akamai) refused the request: an HTTP 403, or an HTTP 200 that carries a bot-challenge
 * page instead of the JSON. It is a block, not a transient failure, so it is never retried; the caller
 * counts it as a failed API attempt, which trips the circuit breaker and falls back to Selenium.
 *
 * @author i.bogatskii
 */
public class ZaraBlockedException extends RuntimeException {

    public ZaraBlockedException(final String message) {
        super(message);
    }
}
