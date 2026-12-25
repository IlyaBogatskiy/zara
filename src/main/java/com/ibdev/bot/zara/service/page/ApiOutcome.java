package com.ibdev.bot.zara.service.page;

import com.ibdev.bot.zara.client.ZaraBlockedException;

import java.io.IOException;

/**
 * How one attempt at Zara's JSON path ended. The three failures all send the caller to Selenium, but
 * they mean different things to the operator, so {@link ApiHealthTracker} words its alert by them.
 *
 * @author i.bogatskii
 */
public enum ApiOutcome {

    /**
     * Usable product data came back.
     */
    SERVED,

    /**
     * No answer at all: connect or read timeout, DNS failure, dropped connection.
     */
    UNREACHABLE,

    /**
     * Akamai refused the request (HTTP 403 or a challenge page).
     */
    BLOCKED,

    /**
     * Zara answered, but without usable product data (an HTTP error, an empty or unexpected body).
     */
    NO_DATA;

    /**
     * Classifies a failed attempt: an {@link IOException} anywhere in the cause chain means that no
     * complete answer arrived.
     */
    static ApiOutcome ofFailure(final Exception failure) {
        if (failure instanceof ZaraBlockedException) {
            return BLOCKED;
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return UNREACHABLE;
            }
        }
        return NO_DATA;
    }
}
