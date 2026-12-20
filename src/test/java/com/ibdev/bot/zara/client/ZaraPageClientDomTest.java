package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The CSS-selector path against the failures seen live on 2026-12-20 in the Docker Chrome: an
 * add-to-cart click that the page drops (about one load in ten; a second click opened the sizes popup
 * at once), and Chrome's own network error page shown instead of the product. Neither is a selector
 * breakage, so neither may surface as {@link ZaraParsingException}, which alerts the operator that the
 * selectors are outdated.
 *
 * @author i.bogatskii
 */
class ZaraPageClientDomTest {

    private static final String LINK =
            "https://www.zara.com/me/en/striped-embroidered-knit-polo-p04938325.html?v1=576268995";

    private final ZaraProperties.Selectors selectors = new ZaraProperties().getSelectors();

    private static ZaraPageClient client(final WebDriver driver, final Duration wait) {
        return new ZaraPageClient(driver, new WebDriverWait(driver, wait), new ZaraProperties().getSelectors(),
                Duration.ofMillis(20));
    }

    @Test
    void lostAddToCartClickIsRepeated() {
        final var driver = FakeZaraPage.driver(this.selectors, null, 2);

        final var snapshot = client(driver, Duration.ofSeconds(2)).checkSizesAvailabilityViaDom(LINK);

        assertThat(snapshot.sizes()).containsExactly(
                Map.entry("M", true),
                Map.entry("L", false),
                Map.entry("*", true));
    }

    /**
     * Re-clicking is bounded: a popup that does not open after a few clicks is a real DOM problem.
     */
    @Test
    void popupThatNeverOpensIsStillASelectorFailure() {
        final var driver = FakeZaraPage.driver(this.selectors, null, 4);

        assertThatThrownBy(() -> client(driver, Duration.ofSeconds(1)).checkSizesAvailabilityViaDom(LINK))
                .isInstanceOf(ZaraParsingException.class);
    }

    @Test
    void chromeErrorPageIsALoadFailureNotASelectorFailure() {
        final var driver = FakeZaraPage.chromeErrorPage("ERR_CERT_VERIFIER_CHANGED");

        assertThatThrownBy(() -> client(driver, Duration.ofMillis(300)).checkSizesAvailability(LINK))
                .isInstanceOf(ZaraPageLoadException.class)
                .isNotInstanceOf(ZaraParsingException.class)
                .hasMessageContaining("ERR_CERT_VERIFIER_CHANGED");
    }

    @Test
    void chromeErrorPageFailsEveryEntryPointTheSameWay() {
        final var driver = FakeZaraPage.chromeErrorPage("ERR_CONNECTION_RESET");
        final var client = client(driver, Duration.ofMillis(300));

        assertThatThrownBy(() -> client.checkSizesAvailabilityViaDom(LINK)).isInstanceOf(ZaraPageLoadException.class);
        assertThatThrownBy(() -> client.loadProductCard(LINK)).isInstanceOf(ZaraPageLoadException.class);
    }
}
