package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The Selenium path reads availability from the product data Zara embeds in every product page
 * ({@code window.zara.viewPayload.product}, the same shape as the products-details API) and falls back
 * to the CSS selectors only when that data is missing or has no matching color. Zara product pages
 * carry no JSON-LD (checked on five live /me/en/ products on 2026-12-20), so this embedded object is
 * the structured source. The fixture is the real viewPayload product of a live page with one size in
 * stock (S-M) and one {@code coming_soon} (L-XL). The driver is {@link FakeZaraPage}: its DOM offers
 * different sizes (M in stock, L out) so each result shows which path produced it.
 *
 * @author i.bogatskii
 */
class ZaraPageClientEmbeddedDataTest {

    private static final String LINK =
            "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html?v1=576268995";
    private static final String LINK_OTHER_COLOR =
            "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html?v1=111111111";
    private static final String LINK_WITHOUT_V1 =
            "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html";

    private final ZaraProperties.Selectors selectors = new ZaraProperties().getSelectors();

    private static String fixture() {
        return FakeZaraPage.viewPayloadFixture();
    }

    private ZaraPageClient client(final String embeddedProductJson) {
        final var driver = FakeZaraPage.driver(this.selectors, embeddedProductJson);
        return new ZaraPageClient(driver, new WebDriverWait(driver, Duration.ofMillis(200)), this.selectors);
    }

    @Test
    void snapshotComesFromEmbeddedProductData() {
        final var snapshot = client(fixture()).checkSizesAvailability(LINK);

        assertThat(snapshot.sizes()).containsExactly(
                Map.entry("S-M", true),
                Map.entry("L-XL", false),
                Map.entry("*", true));
        assertThat(snapshot.price().amount()).isEqualTo(3995L);
        assertThat(snapshot.price().currency()).isEqualTo("EUR");
        assertThat(snapshot.price().fractionDigits()).isEqualTo(2);
    }

    @Test
    void cardComesFromEmbeddedProductData() {
        final var card = client(fixture()).loadProductCard(LINK);

        assertThat(card.getName()).isEqualTo("STRIPED EMBROIDERED KNIT POLO SHIRT");
        assertThat(card.getProductKey()).isEqualTo("04938325");
        assertThat(card.getLink()).isEqualTo(LINK);
        assertThat(card.getSizeDetails())
                .extracting(SizeInfo::getSize, SizeInfo::isSizeAvailability)
                .containsExactly(tuple("S-M", true), tuple("L-XL", false));
        assertThat(card.getPrice().amount()).isEqualTo(3995L);
    }

    @Test
    void singleColorProductIsReadWithoutV1() {
        final var snapshot = client(fixture()).checkSizesAvailability(LINK_WITHOUT_V1);

        assertThat(snapshot.sizes()).containsEntry("S-M", true).containsEntry("L-XL", false);
    }

    @Test
    void missingEmbeddedDataFallsBackToSelectors() {
        final var snapshot = client(null).checkSizesAvailability(LINK);

        assertThat(snapshot.sizes()).containsExactly(
                Map.entry("M", true),
                Map.entry("L", false),
                Map.entry("*", true));
    }

    @Test
    void embeddedDataWithoutTheLinkedColorFallsBackToSelectors() {
        final var snapshot = client(fixture()).checkSizesAvailability(LINK_OTHER_COLOR);

        assertThat(snapshot.sizes()).containsOnlyKeys("M", "L", "*");
    }

    @Test
    void malformedEmbeddedDataFallsBackToSelectors() {
        final var snapshot = client("{not json").checkSizesAvailability(LINK);

        assertThat(snapshot.sizes()).containsOnlyKeys("M", "L", "*");
    }

    @Test
    void domCheckIgnoresEmbeddedData() {
        final var snapshot = client(fixture()).checkSizesAvailabilityViaDom(LINK);

        assertThat(snapshot.sizes()).containsOnlyKeys("M", "L", "*");
    }
}
