package com.ibdev.bot.zara.service.page;

import com.ibdev.bot.zara.client.ZaraApiClient;
import com.ibdev.bot.zara.client.ZaraPageClient;
import com.ibdev.bot.zara.config.ZaraProperties;
import com.ibdev.bot.zara.client.ZaraBlockedException;
import com.ibdev.bot.zara.client.ZaraParsingException;
import com.ibdev.bot.zara.client.ZaraStoreClosedException;
import com.ibdev.bot.zara.client.WebDriverFactory;
import com.ibdev.bot.zara.client.ProductCard;
import com.ibdev.bot.zara.client.ProductSnapshot;
import com.ibdev.bot.zara.notify.AdminNotifier;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

/**
 * Every method: the lightweight JSON API first (~0.5 s), on any problem —
 * fallback to Selenium (~10–30 s). The API is disabled via zara.api.enabled=false.
 *
 * @author i.bogatskii
 */
@Log4j2
@Service
@RequiredArgsConstructor
public class PageServiceImpl implements PageService {

    private final WebDriverFactory webDriverFactory;
    private final ZaraApiClient zaraApiClient;
    private final ZaraProperties properties;
    private final AdminNotifier adminNotifier;
    private final ApiHealthTracker apiHealthTracker;

    @Override
    public ProductCard loadProductCard(final String link) {
        if (this.properties.getApi().isEnabled() && this.apiHealthTracker.shouldTryApi()) {
            try {
                final var viaApi = this.zaraApiClient.loadProductCard(link);
                if (viaApi != null) {
                    this.apiHealthTracker.recordApiOutcome(ApiOutcome.SERVED);
                    return viaApi;
                }
                this.apiHealthTracker.recordApiOutcome(ApiOutcome.NO_DATA);
                log.info("Zara API gave no card for {}, falling back to Selenium.", link);
            } catch (final Exception e) {
                this.apiHealthTracker.recordApiOutcome(ApiOutcome.ofFailure(e));
                log.warn("Zara API card load failed for {} ({}), falling back to Selenium.", link, e.getMessage());
            }
        }

        final var driver = webDriverFactory.create();
        final var wait = webDriverFactory.createWait(driver);

        try {
            final var client = new ZaraPageClient(driver, wait, this.properties.getSelectors());
            return client.loadProductCard(link);
        } catch (final ZaraBlockedException e) {
            alertBrowserBlocked(link, e);
            throw e;
        } catch (final ZaraStoreClosedException e) {
            reportStoreClosed(e);
            throw e;
        } catch (final ZaraParsingException e) {
            this.adminNotifier.alert("selenium-parsing",
                    "Selenium-парсинг карточки сломан: " + e.getMessage() + "\nСсылка: " + link);
            throw e;
        } finally {
            driver.quit();
        }
    }

    @Override
    public ProductSnapshot checkProductSizesAvailability(final String link) {
        if (this.properties.getApi().isEnabled() && this.apiHealthTracker.shouldTryApi()) {
            try {
                final var viaApi = this.zaraApiClient.checkSizesAvailability(link);
                if (viaApi != null && viaApi.sizes() != null && !viaApi.sizes().isEmpty()) {
                    this.apiHealthTracker.recordApiOutcome(ApiOutcome.SERVED);
                    return viaApi;
                }
                this.apiHealthTracker.recordApiOutcome(ApiOutcome.NO_DATA);
                log.info("Zara API gave no data for {}, falling back to Selenium.", link);
            } catch (final Exception e) {
                this.apiHealthTracker.recordApiOutcome(ApiOutcome.ofFailure(e));
                log.warn("Zara API check failed for {} ({}), falling back to Selenium.", link, e.getMessage());
            }
        }

        return checkViaSelenium(link);
    }

    @Override
    public ProductSnapshot checkViaSelenium(final String link) {
        final var driver = webDriverFactory.create();
        final var wait = webDriverFactory.createWait(driver);

        try {
            final var client = new ZaraPageClient(driver, wait, this.properties.getSelectors());
            return client.checkSizesAvailability(link);
        } catch (final ZaraBlockedException e) {
            alertBrowserBlocked(link, e);
            throw e;
        } catch (final ZaraStoreClosedException e) {
            reportStoreClosed(e);
            throw e;
        } catch (final ZaraParsingException e) {
            this.adminNotifier.alert("selenium-parsing",
                    "Selenium-проверка наличия сломана: " + e.getMessage() + "\nСсылка: " + link);
            throw e;
        } finally {
            driver.quit();
        }
    }

    /**
     * One alert for the whole closure, without the product link: it concerns every product, and equal
     * messages fold in the log digest. The JSON failures it caused are forgotten, see
     * {@link ApiHealthTracker#forgetRecentOutcomes()}.
     */
    private void reportStoreClosed(final ZaraStoreClosedException e) {
        this.apiHealthTracker.forgetRecentOutcomes();
        this.adminNotifier.alert("store-closed",
                "🛍 Zara закрыла онлайн-магазин — так бывает перед распродажей. Товары пока не проверяются, "
                        + "подписки сохранены, проверки возобновятся сами после открытия."
                        + (e.announcement() == null ? "" : "\nТекст на сайте: " + e.announcement()));
    }

    /**
     * The browser is the last resort, so a refusal there means the product was not checked at all.
     */
    private void alertBrowserBlocked(final String link, final ZaraBlockedException e) {
        this.adminNotifier.alert("zara-blocked",
                "⛔ Akamai не пустил браузер на страницу Zara, товар не проверен: " + e.getMessage()
                        + "\nСелекторы ни при чём. Возможно, дело в IP-адресе, с которого выходит бот (VPN/прокси)."
                        + "\nСсылка: " + link);
    }
}
