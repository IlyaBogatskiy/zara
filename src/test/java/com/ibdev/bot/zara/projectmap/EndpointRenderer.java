package com.ibdev.bot.zara.projectmap;

import java.util.Comparator;
import java.util.List;

/**
 * Renders {@code endpoints.md}: the HTTP mappings of project controllers, then the scheduled tasks and
 * event listeners, which trigger most of this bot's work.
 */
final class EndpointRenderer {

    private EndpointRenderer() {
    }

    static String render(List<EndpointInfo> endpoints, List<EntryPoint> entryPoints) {
        StringBuilder md = new StringBuilder();
        md.append("# Entry points\n\n");
        md.append(MapText.GENERATED_NOTE).append("\n\n");
        md.append("Telegram updates arrive through the long-polling `UpdatesListener` in `ZaraTelegramListener`; ")
                .append("they are not HTTP endpoints. Full HTTP contract: [openapi.json](openapi.json).\n\n");

        md.append("## HTTP endpoints\n\n");
        List<EndpointInfo> http = endpoints.stream()
                .sorted(Comparator.comparing(EndpointInfo::path).thenComparing(EndpointInfo::httpMethod))
                .toList();
        if (http.isEmpty()) {
            md.append("_None._\n\n");
        } else {
            md.append("| Method | Path | Handler |\n|---|---|---|\n");
            http.forEach(e -> md.append("| ").append(e.httpMethod()).append(" | ").append(e.path())
                    .append(" | ").append(e.handler()).append(" |\n"));
            md.append('\n');
        }

        appendEntryPoints(md, "Scheduled tasks", "Trigger", entryPoints, "scheduled");
        appendEntryPoints(md, "Event listeners", "Event", entryPoints, "event");
        md.append("Framework endpoints (springdoc): /v3/api-docs, /swagger-ui.html.\n");
        return md.toString();
    }

    private static void appendEntryPoints(StringBuilder md, String title, String detailHeader,
                                          List<EntryPoint> entryPoints, String kind) {
        md.append("## ").append(title).append("\n\n");
        List<EntryPoint> matching = entryPoints.stream()
                .filter(e -> e.kind().equals(kind))
                .sorted(Comparator.comparing(EntryPoint::handler).thenComparing(EntryPoint::detail))
                .toList();
        if (matching.isEmpty()) {
            md.append("_None._\n\n");
            return;
        }
        md.append("| Handler | ").append(detailHeader).append(" |\n|---|---|\n");
        matching.forEach(e -> md.append("| ").append(e.handler()).append(" | ").append(e.detail()).append(" |\n"));
        md.append('\n');
    }
}
