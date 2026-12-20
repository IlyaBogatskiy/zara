package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * How the API client reacts when Akamai blocks it. A block must surface as {@link ZaraBlockedException}
 * (so the log and the circuit breaker see "blocked", not a JSON parse error) and must not be retried;
 * a transient server error is still retried once. The inline challenge bodies are minimal synthetic
 * pages with one marker each; {@code fixtures/akamai-challenge.html} is a real captured one.
 *
 * @author i.bogatskii
 */
class ZaraApiClientBlockTest {

    private static final String COLOR_PRODUCT_ID = "495689401";
    private static final String LINK =
            "https://www.zara.com/me/en/100-extra-soft-wool-jumper-p09598104.html?v1=" + COLOR_PRODUCT_ID;
    private static final String ENDPOINT =
            "https://www.zara.com/me/en/products-details?productIds=" + COLOR_PRODUCT_ID + "&ajax=true";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(this.builder).build();
    private final ZaraApiClient client = new ZaraApiClient(this.builder.build(), noCacheBust());

    private static ZaraProperties noCacheBust() {
        final var props = new ZaraProperties();
        props.getApi().setCacheBust(false);
        return props;
    }

    private static String fixture() throws Exception {
        try (var in = ZaraApiClientBlockTest.class.getResourceAsStream("/fixtures/zara-products-details.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<html><head><script src=\"/_sec/verify?provider=interstitial\"></script></head><body></body></html>",
            "<!DOCTYPE html><html><body><form id=\"bm-verify\" method=\"post\"></form></body></html>"
    })
    void challengePageIsReportedAsBlock(final String challengeBody) {
        assertThatThrownBy(() -> this.client.matchFromBody(challengeBody, COLOR_PRODUCT_ID))
                .isInstanceOf(ZaraBlockedException.class)
                .hasMessageContaining("challenge");
    }

    /**
     * The real interstitial Akamai served on 2026-12-20 to a plain (non-browser) GET of a product page,
     * tokens redacted: the markers the detection relies on must be present in the real thing.
     */
    @Test
    void realCapturedChallengePageIsReportedAsBlock() throws Exception {
        final String captured;
        try (var in = getClass().getResourceAsStream("/fixtures/akamai-challenge.html")) {
            captured = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThatThrownBy(() -> this.client.matchFromBody(captured, COLOR_PRODUCT_ID))
                .isInstanceOf(ZaraBlockedException.class);
    }

    @Test
    void challengeServedWithHttp200IsABlockAndNotRetried() {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withSuccess("<html><body><form id=\"bm-verify\"></form></body></html>",
                        MediaType.TEXT_HTML));

        assertThatThrownBy(() -> this.client.checkSizesAvailability(LINK))
                .isInstanceOf(ZaraBlockedException.class);
        this.server.verify();
    }

    @Test
    void forbiddenIsABlockAndNotRetried() {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).body("Access Denied"));

        assertThatThrownBy(() -> this.client.checkSizesAvailability(LINK))
                .isInstanceOf(ZaraBlockedException.class)
                .hasMessageContaining("403");
        this.server.verify();
    }

    @Test
    void transientServerErrorIsRetriedOnce() throws Exception {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

        final var snapshot = this.client.checkSizesAvailability(LINK);

        assertThat(snapshot).isNotNull();
        assertThat(snapshot.sizes()).containsKey("XS");
        this.server.verify();
    }
}
