package com.ibdev.bot.zara.projectmap;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The beans page and the generated bean-dependency diagram: project beans in full with both edge
 * directions, everything else only counted.
 */
class BeanMapRendererTest {

    private static final BeanInfo SCHEDULER = new BeanInfo("monitoringScheduler",
            "com.ibdev.bot.zara.scheduler.MonitoringScheduler", "singleton", BeanOrigin.PROJECT,
            List.of("pageService", "zaraProperties"), List.of(), false);

    private static final BeanInfo PAGE_SERVICE = new BeanInfo("pageService",
            "com.ibdev.bot.zara.service.page.PageServiceImpl", "singleton", BeanOrigin.PROJECT,
            List.of(), List.of("monitoringScheduler"), false);

    private static final BeanInfo DATA_SOURCE = new BeanInfo("dataSource",
            "com.zaxxer.hikari.HikariDataSource", "singleton", BeanOrigin.AUTO_CONFIGURATION,
            List.of(), List.of(), false);

    private static final List<BeanInfo> BEANS = List.of(SCHEDULER, PAGE_SERVICE, DATA_SOURCE);

    @Test
    void rendersProjectBeansWithBothDirections() {
        String md = BeanMapRenderer.renderBeans(BEANS);

        assertThat(md).contains("### monitoringScheduler");
        assertThat(md).contains("- Type: `com.ibdev.bot.zara.scheduler.MonitoringScheduler`");
        assertThat(md).contains("- Depends on: `pageService`, `zaraProperties`");
        String pageService = md.substring(md.indexOf("### pageService"));
        assertThat(pageService).contains("- Used by: `monitoringScheduler`");
    }

    @Test
    void countsBeansByOrigin() {
        assertThat(BeanMapRenderer.renderBeans(BEANS))
                .contains("Project beans: 2. Other beans: 1 (auto-configuration 1, framework 0).");
    }

    @Test
    void summarizesOtherBeansByPackage() {
        BeanInfo jsonMapper = new BeanInfo("jsonMapper", "tools.jackson.databind.json.JsonMapper", "singleton",
                BeanOrigin.FRAMEWORK, List.of(), List.of(), false);

        String md = BeanMapRenderer.renderBeans(List.of(SCHEDULER, DATA_SOURCE, jsonMapper));

        assertThat(md).contains("## Other beans by package");
        assertThat(md).contains("| com.zaxxer.hikari | 1 |");
        assertThat(md).contains("| tools.jackson.databind.json | 1 |");
        assertThat(md).doesNotContain("### dataSource");
    }

    /**
     * Spring numbers generated bean names ({@code jpa.named-queries#0}, {@code #1}) in registration
     * order, which differs between runs; the committed page must not churn on that.
     */
    @Test
    void hidesRegistrationOrderCountersInGeneratedNames() {
        BeanInfo repository = new BeanInfo("productRepository", "com.ibdev.bot.zara.storage.repo.ProductRepository",
                "singleton", BeanOrigin.PROJECT,
                List.of("jpa.ProductRepository.fragments#0", "jpa.named-queries#1", "jpaMappingContext"),
                List.of(), false);

        String md = BeanMapRenderer.renderBeans(List.of(repository));

        assertThat(md).contains(
                "- Depends on: `jpa.ProductRepository.fragments#n`, `jpa.named-queries#n`, `jpaMappingContext`");
    }

    @Test
    void marksMockedBeans() {
        BeanInfo telegramBot = new BeanInfo("telegramBot", "com.pengrad.telegrambot.TelegramBot", "singleton",
                BeanOrigin.PROJECT, List.of(), List.of(), true);

        String md = BeanMapRenderer.renderBeans(List.of(telegramBot));

        assertThat(md).contains("### telegramBot");
        assertThat(md).contains("- Note: mocked in the export (Telegram is not contacted).");
    }

    @Test
    void graphHasOnlyProjectEdges() {
        String puml = BeanMapRenderer.renderBeanGraph(BEANS);

        assertThat(puml).startsWith("@startuml\n");
        assertThat(puml).contains("[monitoringScheduler] --> [pageService]");
        assertThat(puml).contains("package \"scheduler\" {");
        assertThat(puml).contains("package \"service.page\" {");
        assertThat(puml).doesNotContain("zaraProperties").doesNotContain("dataSource");
        assertThat(puml.strip()).endsWith("@enduml");
    }
}
