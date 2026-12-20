package com.ibdev.bot.zara.client;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The card keeps Zara's "coming back" sizes apart from plain out-of-stock ones: {@code back_soon} and
 * {@code coming_soon} stay not-in-stock (monitoring is unchanged) but are flagged comingSoon so the
 * picker can say «скоро в продаже».
 *
 * @author i.bogatskii
 */
class ProductJsonParserTest {

    private static final String LINK =
            "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html?v1=576268995";

    private final ProductJsonParser parser = new ProductJsonParser();

    private ProductCard cardOf(final String productJson, final String colorProductId) {
        final var product = this.parser.readProduct(productJson);
        return this.parser.toCard(this.parser.matchColor(product, colorProductId), LINK);
    }

    @Test
    void realPageMarksComingSoonSize() {
        final var card = cardOf(FakeZaraPage.viewPayloadFixture(), "576268995");

        assertThat(card.getSizeDetails())
                .extracting(SizeInfo::getSize, SizeInfo::isSizeAvailability, SizeInfo::isComingSoon)
                .containsExactly(tuple("S-M", true, false), tuple("L-XL", false, true));
    }

    @Test
    void backSoonIsComingSoonAndStillOutOfStock() {
        final var json = """
                {"name":"JUMPER","detail":{"colors":[{"productId":7,"price":1990,
                  "pricing":{"price":{"currency":{"code":"EUR","exponent":-2}}},
                  "sizes":[{"name":"S","availability":"back_soon"},
                           {"name":"M","availability":"out_of_stock"},
                           {"name":"L","availability":"in_stock"}]}]}}
                """;

        final var card = cardOf(json, "7");

        assertThat(card.getSizeDetails())
                .extracting(SizeInfo::getSize, SizeInfo::isSizeAvailability, SizeInfo::isComingSoon)
                .containsExactly(tuple("S", false, true), tuple("M", false, false), tuple("L", true, false));
    }
}
