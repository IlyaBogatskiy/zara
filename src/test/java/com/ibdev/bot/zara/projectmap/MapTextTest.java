package com.ibdev.bot.zara.projectmap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Formatting and file-writing rules shared by every project-map generator: the map must render
 * identically on every machine (this one runs with a Russian default locale) and keep non-ASCII text.
 */
class MapTextTest {

    @Test
    void percentUsesDotEvenUnderRussianLocale() {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ru-RU"));
            assertThat(MapText.percent(9331, 12190)).isEqualTo("76.5");
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    void percentOfEmptyTotalIsNa() {
        assertThat(MapText.percent(0, 0)).isEqualTo("n/a");
    }

    @Test
    void writeUtf8KeepsCyrillicAndUsesLf(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("a/b.md");

        MapText.writeUtf8(file, "Привет\r\nмир");

        assertThat(Files.readString(file, StandardCharsets.UTF_8)).isEqualTo("Привет\nмир\n");
    }

    @Test
    void writeUtf8CollapsesTrailingNewlinesToOne(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("c.md");

        MapText.writeUtf8(file, "line\n\n\n");

        assertThat(Files.readString(file, StandardCharsets.UTF_8)).isEqualTo("line\n");
    }
}
