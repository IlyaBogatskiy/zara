package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import org.mockito.invocation.InvocationOnMock;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.mockito.Answers.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

/**
 * A scripted product page for Selenium-path tests, no browser involved. The page embeds a given
 * product JSON as {@code window.zara.viewPayload.product} (null: none), reports
 * {@code document.readyState == "complete"}, and its DOM has an add-to-cart button and two size rows,
 * M in stock and L out of stock — sizes that differ from the fixture's, so a result shows which source
 * produced it.
 *
 * @author i.bogatskii
 */
public final class FakeZaraPage {

    private FakeZaraPage() {
    }

    /**
     * The real viewPayload product of a live page: S-M in stock, L-XL coming_soon, 39.95 EUR, color
     * productId 576268995.
     */
    public static String viewPayloadFixture() {
        try (var in = FakeZaraPage.class.getResourceAsStream("/fixtures/zara-page-view-payload-product.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static WebDriver driver(final ZaraProperties.Selectors selectors, final String embeddedProductJson) {
        final var addToCart = element(Map.of(), "");
        final var rows = List.of(
                sizeRow(selectors, "M", "size-in-stock"),
                sizeRow(selectors, "L", "size-out-of-stock"));

        return mock(WebDriver.class, withSettings()
                .extraInterfaces(JavascriptExecutor.class)
                .defaultAnswer(invocation -> switch (invocation.getMethod().getName()) {
                    case "executeScript" -> script(invocation, embeddedProductJson);
                    case "findElements" -> matches(invocation, selectors.getSizeRow()) ? rows : List.of();
                    case "findElement" -> {
                        if (matches(invocation, selectors.getAddToCart())) {
                            yield addToCart;
                        }
                        if (matches(invocation, selectors.getSizeRow())) {
                            yield rows.getFirst();
                        }
                        throw new NoSuchElementException(invocation.getArgument(0).toString());
                    }
                    default -> RETURNS_DEFAULTS.answer(invocation);
                }));
    }

    private static Object script(final InvocationOnMock invocation, final String embeddedProductJson) {
        final String script = invocation.getArgument(0);
        if (script.contains("viewPayload")) {
            return embeddedProductJson;
        }
        return script.contains("readyState") ? "complete" : null;
    }

    private static boolean matches(final InvocationOnMock invocation, final String css) {
        return invocation.getArgument(0, By.class).toString().contains(css);
    }

    private static WebElement sizeRow(final ZaraProperties.Selectors selectors, final String label,
                                      final String qaAction) {
        final var labelElement = element(Map.of(), label);
        final var button = element(Map.of("data-qa-action", qaAction), "");
        return mock(WebElement.class, invocation -> {
            if ("findElement".equals(invocation.getMethod().getName())) {
                return matches(invocation, selectors.getSizeLabel()) ? labelElement : button;
            }
            return RETURNS_DEFAULTS.answer(invocation);
        });
    }

    private static WebElement element(final Map<String, String> attributes, final String text) {
        return mock(WebElement.class, invocation -> switch (invocation.getMethod().getName()) {
            case "getAttribute", "getDomAttribute" -> attributes.get(invocation.<String>getArgument(0));
            case "isEnabled", "isDisplayed" -> true;
            case "getText" -> text;
            default -> RETURNS_DEFAULTS.answer(invocation);
        });
    }
}
