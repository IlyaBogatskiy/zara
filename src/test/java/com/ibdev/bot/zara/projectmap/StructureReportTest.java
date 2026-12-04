package com.ibdev.bot.zara.projectmap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The structure page of the project map: packages and source files, each with the first sentence
 * of its type Javadoc so an agent can tell what a class is for without opening it.
 */
class StructureReportTest {

    @Test
    void firstSentenceCutsAtFirstPeriod() {
        assertThat(StructureReport.firstSentence("/**\n * Polls Zara. Then reports.\n */")).isEqualTo("Polls Zara.");
    }

    @Test
    void firstSentenceUnwrapsCodeTags() {
        assertThat(StructureReport.firstSentence("/** Uses {@code ProductCard} cache. */"))
                .isEqualTo("Uses ProductCard cache.");
    }

    @Test
    void firstSentenceKeepsCyrillic() {
        assertThat(StructureReport.firstSentence("/** Карта проекта. Ещё. */")).isEqualTo("Карта проекта.");
    }

    @Test
    void firstSentenceStopsAtBlockTags() {
        assertThat(StructureReport.firstSentence("/**\n * @author i.bogatskii\n */")).isEmpty();
        assertThat(StructureReport.firstSentence("/**\n * Context smoke test\n * @author x\n */"))
                .isEqualTo("Context smoke test");
    }

    @Test
    void rendersPackagesAndClassesWithJavadoc(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/ibdev/bot/zara/cache/ProductCardCache.java", """
                package com.ibdev.bot.zara.cache;

                import org.springframework.stereotype.Component;

                /**
                 * Caffeine card cache.
                 */
                @Component
                @SuppressWarnings(value = "unused")
                public class ProductCardCache {
                }
                """);
        write(project, "src/main/java/com/ibdev/bot/zara/util/Sizes.java", """
                /** File header, not about the type. */
                package com.ibdev.bot.zara.util;

                import java.util.List;

                public final class Sizes {
                }
                """);
        write(project, "src/main/java/com/ibdev/bot/zara/ZaraBotApplication.java", """
                package com.ibdev.bot.zara;

                /** Entry point. */
                public class ZaraBotApplication {
                }
                """);

        String md = StructureReport.render(project);

        assertThat(md).contains("## Main (src/main/java)");
        assertThat(md).contains("### cache\n\n- `ProductCardCache`: Caffeine card cache.\n");
        assertThat(md).contains("### util\n\n- `Sizes`\n");
        assertThat(md).contains("### (root)\n\n- `ZaraBotApplication`: Entry point.\n");
        assertThat(md.indexOf("### (root)")).isLessThan(md.indexOf("### cache"));
        assertThat(md.indexOf("### cache")).isLessThan(md.indexOf("### util"));
        assertThat(md).doesNotContain("### com.ibdev.bot.zara");
    }

    @Test
    void annotationArgumentsMayContainParenthesesInStrings(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/ibdev/bot/zara/api/OperatorController.java", """
                package com.ibdev.bot.zara.api;

                /**
                 * REST API for testing and diagnostics.
                 *
                 * @author i.bogatskii
                 */
                @Tag(name = "Operator API", description = "Диагностика (без аутентификации — только локально)")
                @RequestMapping("/api")
                public class OperatorController {
                }
                """);

        assertThat(StructureReport.render(project))
                .contains("- `OperatorController`: REST API for testing and diagnostics.\n");
    }

    @Test
    void rendersTestSectionSeparately(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/ibdev/bot/zara/util/Sizes.java", "package com.ibdev.bot.zara.util;\nclass Sizes {}\n");
        write(project, "src/test/java/com/ibdev/bot/zara/util/SizesTest.java", """
                package com.ibdev.bot.zara.util;

                /** Fuzzy size matching. */
                class SizesTest {
                }
                """);

        String md = StructureReport.render(project);
        String testSection = md.substring(md.indexOf("## Test (src/test/java)"));

        assertThat(testSection).contains("- `SizesTest`: Fuzzy size matching.");
        assertThat(md.substring(0, md.indexOf("## Test (src/test/java)"))).doesNotContain("SizesTest");
    }

    private static void write(Path project, String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
