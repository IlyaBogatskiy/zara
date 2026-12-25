package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The fast path reads the product page's own JSON ({@code <product page>?ajax=true}, what zara.com's
 * front end loads on in-site navigation) instead of the {@code products-details} endpoint, which Akamai
 * refuses to a client without its page-script cookies. The fixture is the real response for a live
 * product captured on 2026-12-22 (XS/S/M in stock, L sold out), trimmed to its {@code product} object:
 * the rest of the response is the site's front-end config, full of third-party client keys.
 *
 * @author i.bogatskii
 */
class ZaraApiClientProductPageTest {

    private static final String COLOR_PRODUCT_ID = "618972876";
    private static final String PAGE = "https://www.zara.com/me/en/combined-lace-midi-dress-p08613999.html";
    private static final String LINK = PAGE + "?v1=" + COLOR_PRODUCT_ID;
    private static final String ENDPOINT = LINK + "&ajax=true";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(this.builder).build();
    private final ZaraApiClient client = new ZaraApiClient(this.builder.build(), noCacheBust());

    private static ZaraProperties noCacheBust() {
        final var props = new ZaraProperties();
        props.getApi().setCacheBust(false);
        return props;
    }

    private static String fixture() throws Exception {
        try (var in = ZaraApiClientProductPageTest.class.getResourceAsStream("/fixtures/zara-product-page-ajax.json")) {
            assertThat(in).as("fixture present on classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void readsSizesAndPriceFromTheProductPageJson() throws Exception {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

        final var snapshot = this.client.checkSizesAvailability(LINK);

        assertThat(snapshot).isNotNull();
        assertThat(snapshot.sizes()).containsExactly(
                Map.entry("XS", true),
                Map.entry("S", true),
                Map.entry("M", true),
                Map.entry("L", false),
                Map.entry("*", true));
        assertThat(snapshot.price().amount()).isEqualTo(4995L);
        assertThat(snapshot.price().currency()).isEqualTo("EUR");
        assertThat(snapshot.price().fractionDigits()).isEqualTo(2);
        this.server.verify();
    }

    @Test
    void cardComesFromTheProductPageJson() throws Exception {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

        final var card = this.client.loadProductCard(LINK);

        assertThat(card).isNotNull();
        assertThat(card.getName()).isEqualTo("LACE COMBINED MIDI DRESS");
        assertThat(card.getProductKey()).isEqualTo("08613999");
        assertThat(card.getSizeDetails())
                .extracting(SizeInfo::getSize, SizeInfo::isSizeAvailability)
                .containsExactly(tuple("XS", true), tuple("S", true), tuple("M", true), tuple("L", false));
        this.server.verify();
    }

    /**
     * A link without {@code v1} used to skip the API entirely; the page JSON is still unambiguous for a
     * single-color product.
     */
    @Test
    void linkWithoutColorParamUsesTheOnlyColor() throws Exception {
        this.server.expect(ExpectedCount.once(), requestTo(PAGE + "?ajax=true"))
                .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

        final var snapshot = this.client.checkSizesAvailability(PAGE);

        assertThat(snapshot).isNotNull();
        assertThat(snapshot.sizes()).containsEntry("XS", true).containsEntry("L", false);
        this.server.verify();
    }

    /**
     * The request always goes to www.zara.com with only the link's path and color: a link pointing elsewhere must
     * not make the bot fetch an arbitrary host.
     */
    @Test
    void requestAlwaysGoesToZaraWhateverTheLinkHost() throws Exception {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withSuccess(fixture(), MediaType.APPLICATION_JSON));

        this.client.checkSizesAvailability(
                "https://example.org/me/en/combined-lace-midi-dress-p08613999.html?v1=" + COLOR_PRODUCT_ID);

        this.server.verify();
    }

    /**
     * Zara answers 410 Gone for a product taken off sale: that is a definite "unavailable", the same as
     * the Selenium "product unavailable" page, so it is neither retried nor treated as an API failure.
     */
    @Test
    void goneProductIsWhollyUnavailableAndNotRetried() {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatus.GONE).contentType(MediaType.APPLICATION_JSON).body("{}"));

        final var snapshot = this.client.checkSizesAvailability(LINK);

        assertThat(snapshot).isNotNull();
        assertThat(snapshot.sizes()).containsExactly(Map.entry("*", false));
        assertThat(snapshot.price()).isNull();
        this.server.verify();
    }

    @Test
    void goneProductHasNoCard() {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatus.GONE).contentType(MediaType.APPLICATION_JSON).body("{}"));

        assertThat(this.client.loadProductCard(LINK)).isNull();
        this.server.verify();
    }

    /**
     * Zara's ajax redirect: status 278 with {@code {"location": ...}} instead of a product, e.g. for a
     * link whose slug no longer resolves. There is no product to read.
     */
    @Test
    void ajaxRedirectGivesNoData() {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withStatus(HttpStatusCode.valueOf(278)).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"location\":\"https://www.zara.com/me/en/?ajax=true\",\"body\":{}}"));

        assertThat(this.client.checkSizesAvailability(LINK)).isNull();
        this.server.verify();
    }

    /**
     * Only a 410 means "taken off sale": an empty 2xx body is missing data, and reading it as a gone
     * product would send a false sold-out to every in-stock watcher.
     */
    @Test
    void emptyBodyIsNoDataNotAGoneProduct() {
        this.server.expect(ExpectedCount.once(), requestTo(ENDPOINT))
                .andRespond(withSuccess());

        assertThat(this.client.checkSizesAvailability(LINK)).isNull();
        this.server.verify();
    }

    @Test
    void buildEndpointAppendsUniqueCacheBustWhenEnabled() {
        final var c = new ZaraApiClient(null, new ZaraProperties());

        final var url1 = c.buildEndpoint(LINK);
        final var url2 = c.buildEndpoint(LINK);

        assertThat(url1).startsWith(ENDPOINT + "&_=");
        assertThat(url1).isNotEqualTo(url2);
    }

    /**
     * Zara answers with the default color unless asked for one: without {@code v1} three of the five
     * products monitored on 2026-12-25 came back in another color, so each check read as "no data" and
     * went to Selenium. The other link params (sharing tags) stay out, and so does a malformed color.
     */
    @Test
    void buildEndpointAsksForTheLinkedColorOnly() {
        assertThat(this.client.buildEndpoint(LINK + "&utm_campaign=productShare")).isEqualTo(ENDPOINT);
        assertThat(this.client.buildEndpoint(PAGE + "?v1=12%23x")).isEqualTo(PAGE + "?ajax=true");
    }

    @Test
    void buildEndpointOmitsCacheBustWhenDisabled() {
        assertThat(this.client.buildEndpoint(LINK)).isEqualTo(ENDPOINT);
    }

    @Test
    void linkWithoutAStorePathIsNotApplicable() {
        assertThat(this.client.buildEndpoint("https://www.zara.com/combined-lace-midi-dress-p08613999.html"))
                .isNull();
        assertThat(this.client.checkSizesAvailability("https://www.zara.com/")).isNull();
    }
}
