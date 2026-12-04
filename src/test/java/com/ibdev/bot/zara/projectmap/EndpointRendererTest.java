package com.ibdev.bot.zara.projectmap;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The entry-points page: HTTP endpoints of project controllers plus the scheduled tasks and event
 * listeners, which are this bot's main triggers.
 */
class EndpointRendererTest {

    @Test
    void rendersHttpTableSortedByPathThenMethod() {
        String md = EndpointRenderer.render(List.of(
                new EndpointInfo("POST", "/api/subscriptions", "OperatorController#subscribe"),
                new EndpointInfo("GET", "/api/subscriptions", "OperatorController#list"),
                new EndpointInfo("GET", "/api/availability", "OperatorController#availability")), List.of());

        assertThat(md).contains("| GET | /api/availability | OperatorController#availability |");
        assertThat(md.indexOf("/api/availability")).isLessThan(md.indexOf("| GET | /api/subscriptions"));
        assertThat(md.indexOf("| GET | /api/subscriptions")).isLessThan(md.indexOf("| POST | /api/subscriptions"));
    }

    @Test
    void rendersScheduledAndEventSections() {
        String md = EndpointRenderer.render(List.of(), List.of(
                new EntryPoint("event", "AdminLifecycleNotifier#onStartup", "ApplicationReadyEvent"),
                new EntryPoint("scheduled", "MonitoringScheduler#monitor", "fixedDelayString=${zara.monitor.period-ms}")));

        String scheduled = md.substring(md.indexOf("## Scheduled tasks"), md.indexOf("## Event listeners"));
        String events = md.substring(md.indexOf("## Event listeners"));
        assertThat(scheduled).contains("| MonitoringScheduler#monitor | fixedDelayString=${zara.monitor.period-ms} |");
        assertThat(scheduled).doesNotContain("onStartup");
        assertThat(events).contains("| AdminLifecycleNotifier#onStartup | ApplicationReadyEvent |");
    }
}
