package com.ibdev.bot.zara.config;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.chrome.ChromeOptions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code zara.driver.headless} decides whether Chrome gets {@code --headless=new}. Headless stays the
 * default; turning it off is for a host with a display server (the selenium/standalone-chrome
 * container runs Xvfb), because a headful browser is reported to pass Akamai where headless gets 403.
 *
 * @author i.bogatskii
 */
class WebDriverConfigTest {

    @SuppressWarnings("unchecked")
    private static List<String> arguments(final ChromeOptions options) {
        final var chrome = (Map<String, Object>) options.asMap().get(ChromeOptions.CAPABILITY);
        return (List<String>) chrome.get("args");
    }

    @Test
    void headlessByDefault() {
        final var options = new WebDriverConfig().chromeOptions(new ZaraProperties());

        assertThat(arguments(options)).contains("--headless=new");
    }

    @Test
    void headfulWhenHeadlessIsOff() {
        final var properties = new ZaraProperties();
        properties.getDriver().setHeadless(false);

        final var options = new WebDriverConfig().chromeOptions(properties);

        assertThat(arguments(options))
                .doesNotContain("--headless=new")
                .contains("--window-size=1920,1080");
    }
}
