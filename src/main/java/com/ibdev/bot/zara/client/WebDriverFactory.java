package com.ibdev.bot.zara.client;

import com.ibdev.bot.zara.config.ZaraProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.stereotype.Component;

import java.net.MalformedURLException;
import java.net.URI;
import java.time.Duration;

/**
 * Creates WebDriver instances: a local ChromeDriver by default, or a RemoteWebDriver
 * when zara.driver.remote-url points to a Selenium Grid / standalone-chrome container
 * (the Docker Compose setup).
 *
 * @author i.bogatskii
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class WebDriverFactory {

    private final ChromeOptions chromeOptions;
    private final ZaraProperties properties;

    public WebDriver create() {
        final var driver = newDriver(System.nanoTime());
        configureTimeouts(driver);
        return driver;
    }

    /**
     * The driver logs its session's life on {@code quit()} in one line — how long the session took to
     * start, how long it was used and how long closing it took — so a slow monitoring tick can be split
     * into session start, page load ({@link ZaraPageClient}) and session close.
     */
    private WebDriver newDriver(final long requested) {
        final var remoteUrl = properties.getDriver().getRemoteUrl();
        if (remoteUrl == null || remoteUrl.isBlank()) {
            return new ChromeDriver(chromeOptions) {
                private final long ready = System.nanoTime();

                @Override
                public void quit() {
                    final var quitting = System.nanoTime();
                    super.quit();
                    logSession(requested, this.ready, quitting);
                }
            };
        }

        try {
            return new RemoteWebDriver(URI.create(remoteUrl).toURL(), chromeOptions) {
                private final long ready = System.nanoTime();

                @Override
                public void quit() {
                    final var quitting = System.nanoTime();
                    super.quit();
                    logSession(requested, this.ready, quitting);
                }
            };
        } catch (final MalformedURLException e) {
            throw new IllegalStateException("Invalid zara.driver.remote-url: " + remoteUrl, e);
        }
    }

    private static void logSession(final long requested, final long ready, final long quitting) {
        log.info("Selenium session: started in {} ms, used {} ms, closed in {} ms.",
                Duration.ofNanos(ready - requested).toMillis(),
                Duration.ofNanos(quitting - ready).toMillis(),
                Duration.ofNanos(System.nanoTime() - quitting).toMillis());
    }

    /**
     * Caps a single {@code driver.get} so a hung scrape (challenge page / stalled network) fails fast
     * instead of blocking the single-threaded scheduler for the driver's ~300 s default. A non-positive
     * {@code page-load-timeout-seconds} leaves the driver default untouched.
     */
    void configureTimeouts(final WebDriver driver) {
        final var seconds = properties.getDriver().getPageLoadTimeoutSeconds();
        if (seconds <= 0) {
            return;
        }
        driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(seconds));
    }

    public WebDriverWait createWait(final WebDriver driver) {
        return new WebDriverWait(driver, Duration.ofSeconds(properties.getDriver().getWaitSeconds()));
    }
}
