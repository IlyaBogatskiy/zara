package com.ibdev.bot.zara.projectmap;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The committed {@code openapi.json} must be byte-stable: the export runs on a random port, which
 * springdoc writes into {@code servers}, and key order must not depend on handler registration.
 */
class OpenApiNormalizerTest {

    @Test
    void dropsServersAndSortsKeysRecursively() {
        String json = OpenApiNormalizer.normalize(
                "{\"servers\":[{\"url\":\"http://localhost:5555\"}],\"paths\":{\"/b\":{},\"/a\":{}},\"info\":{\"title\":\"x\"}}");

        assertThat(json).doesNotContain("servers").doesNotContain("5555");
        assertThat(json.indexOf("\"info\"")).isLessThan(json.indexOf("\"paths\""));
        assertThat(json.indexOf("\"/a\"")).isLessThan(json.indexOf("\"/b\""));
        assertThat(json).endsWith("\n").doesNotContain("\r");
    }

    @Test
    void sortsKeysInsideArrays() {
        String json = OpenApiNormalizer.normalize("{\"tags\":[{\"name\":\"n\",\"description\":\"d\"}]}");

        assertThat(json.indexOf("\"description\"")).isLessThan(json.indexOf("\"name\""));
    }
}
