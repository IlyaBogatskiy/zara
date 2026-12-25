package com.ibdev.bot.zara.service.page;

import com.ibdev.bot.zara.client.ZaraBlockedException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import java.io.EOFException;
import java.net.http.HttpConnectTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpStatus.BAD_GATEWAY;

/**
 * Which failure of the JSON path means what: no answer, a refusal by Akamai, or an answer without data.
 *
 * @author i.bogatskii
 */
class ApiOutcomeTest {

    @Test
    void ioFailureMeansZaraWasNotReached() {
        assertThat(ApiOutcome.ofFailure(new ResourceAccessException("I/O error on GET request",
                new HttpConnectTimeoutException("HTTP connect timed out")))).isEqualTo(ApiOutcome.UNREACHABLE);
        assertThat(ApiOutcome.ofFailure(new RestClientException("Error while extracting response",
                new EOFException("SSL peer shut down incorrectly")))).isEqualTo(ApiOutcome.UNREACHABLE);
    }

    @Test
    void akamaiRefusalIsABlock() {
        assertThat(ApiOutcome.ofFailure(new ZaraBlockedException("Zara API blocked: HTTP 403")))
                .isEqualTo(ApiOutcome.BLOCKED);
    }

    @Test
    void anythingElseIsAnAnswerWithoutData() {
        assertThat(ApiOutcome.ofFailure(new HttpServerErrorException(BAD_GATEWAY))).isEqualTo(ApiOutcome.NO_DATA);
        assertThat(ApiOutcome.ofFailure(new IllegalStateException("unexpected JSON"))).isEqualTo(ApiOutcome.NO_DATA);
    }
}
