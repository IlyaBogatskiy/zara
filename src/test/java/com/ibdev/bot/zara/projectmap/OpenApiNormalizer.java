package com.ibdev.bot.zara.projectmap;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.TreeMap;

/**
 * Makes springdoc's {@code /v3/api-docs} output byte-stable for committing: drops the top-level
 * {@code servers} (it carries the export's random port), sorts every object's keys and pretty-prints
 * with LF line endings.
 */
final class OpenApiNormalizer {

    private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private OpenApiNormalizer() {
    }

    static String normalize(String json) {
        JsonNode root = MAPPER.readTree(json);
        if (root instanceof ObjectNode object) {
            object.remove("servers");
        }
        return MAPPER.writeValueAsString(sorted(root)).replace("\r\n", "\n") + "\n";
    }

    private static JsonNode sorted(JsonNode node) {
        if (node instanceof ObjectNode object) {
            Map<String, JsonNode> fields = new TreeMap<>();
            object.properties().forEach(entry -> fields.put(entry.getKey(), sorted(entry.getValue())));
            ObjectNode copy = MAPPER.createObjectNode();
            fields.forEach(copy::set);
            return copy;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = MAPPER.createArrayNode();
            array.forEach(element -> copy.add(sorted(element)));
            return copy;
        }
        return node;
    }
}
