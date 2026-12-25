package com.ibdev.bot.zara.client;

/**
 * Zara closed the country's online store and shows a splash page on every address instead of the product,
 * as in the hour before the winter sale of 2026-12-25. Nothing is broken and nothing is known about the
 * stock, so it is deliberately neither a {@link ZaraParsingException} (outdated selectors) nor a
 * {@link ZaraBlockedException} (Akamai refused the bot).
 *
 * @author i.bogatskii
 */
public class ZaraStoreClosedException extends RuntimeException {

    private final String announcement;

    /**
     * @param announcement the splash page's own text, in the store's language, or null when it has none
     */
    public ZaraStoreClosedException(final String announcement) {
        super("Zara closed its online store" + (announcement == null ? "" : ": " + announcement));
        this.announcement = announcement;
    }

    public String announcement() {
        return this.announcement;
    }
}
