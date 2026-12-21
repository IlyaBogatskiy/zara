package com.ibdev.bot.zara.client;

/**
 * The browser could not load the product page at all and shows its own network error page (for example
 * {@code ERR_CERT_VERIFIER_CHANGED}). A transient browser or network failure, not a Zara DOM change, so
 * it is deliberately not a {@link ZaraParsingException}: that one alerts the operator that the
 * selectors are outdated.
 *
 * @author i.bogatskii
 */
public class ZaraPageLoadException extends RuntimeException {

    public ZaraPageLoadException(final String message) {
        super(message);
    }

    public ZaraPageLoadException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
