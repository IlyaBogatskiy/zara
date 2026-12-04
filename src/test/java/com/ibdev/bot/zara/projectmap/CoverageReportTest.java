package com.ibdev.bot.zara.projectmap;

import com.ibdev.bot.zara.projectmap.CoverageReport.TestTotals;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The coverage page of the project map, rendered from JaCoCo's CSV and Surefire's XML reports.
 * Expected numbers are worked out by hand from the fixture below.
 */
class CoverageReportTest {

    private static final String HEADER = "GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,"
            + "BRANCH_MISSED,BRANCH_COVERED,LINE_MISSED,LINE_COVERED,COMPLEXITY_MISSED,COMPLEXITY_COVERED,"
            + "METHOD_MISSED,METHOD_COVERED";

    /**
     * Totals: instructions 50/68, branches 2/4, lines 21/28, methods 6/9.
     * Package cache: lines 21/25, branches 2/4. Root package: lines 0/3, no branches.
     * CacheApi is an interface with no lines at all.
     */
    private static final List<String> CSV = List.of(
            HEADER,
            "zara,com.ibdev.bot.zara.cache,ProductCardCache,10,30,2,2,4,16,1,3,1,4",
            "zara,com.ibdev.bot.zara.cache,CacheStats,0,20,0,0,0,5,0,2,0,2",
            "zara,com.ibdev.bot.zara.cache,CacheApi,0,0,0,0,0,0,0,0,0,0",
            "zara,com.ibdev.bot.zara,ZaraBotApplication,8,0,0,0,3,0,2,0,2,0");

    private static final TestTotals GREEN = new TestTotals(10, 0, 0);

    @Test
    void rendersTotalsTable() {
        String md = CoverageReport.render(CSV, GREEN);

        assertThat(md).contains("| INSTRUCTION | 50 | 68 | 73.5 |");
        assertThat(md).contains("| BRANCH | 2 | 4 | 50.0 |");
        assertThat(md).contains("| LINE | 21 | 28 | 75.0 |");
        assertThat(md).contains("| METHOD | 6 | 9 | 66.7 |");
    }

    @Test
    void rendersPackagesRelativeToBasePackage() {
        String md = CoverageReport.render(CSV, GREEN);

        assertThat(md).contains("| (root) | 0.0 | n/a | 3 |");
        assertThat(md).contains("| cache | 84.0 | 50.0 | 25 |");
        assertThat(md.indexOf("| (root) |")).isLessThan(md.indexOf("| cache |"));
        assertThat(md).doesNotContain("| com.ibdev.bot.zara");
    }

    @Test
    void listsLeastCoveredClassesAscending() {
        String md = CoverageReport.render(CSV, GREEN);
        String section = md.substring(md.indexOf("## Least covered classes"));

        assertThat(section).contains("| ZaraBotApplication | 0.0 | 3 |");
        assertThat(section).contains("| cache.ProductCardCache | 80.0 | 4 |");
        assertThat(section).contains("| cache.CacheStats | 100.0 | 0 |");
        assertThat(section.indexOf("ZaraBotApplication")).isLessThan(section.indexOf("cache.ProductCardCache"));
        assertThat(section.indexOf("cache.ProductCardCache")).isLessThan(section.indexOf("cache.CacheStats"));
        assertThat(section).doesNotContain("CacheApi");
    }

    @Test
    void leastCoveredListBreaksTiesByNameAndStopsAtFifteen() {
        List<String> csv = new ArrayList<>(List.of(HEADER));
        for (int i = 15; i >= 0; i--) {
            csv.add("zara,com.ibdev.bot.zara.util,C%02d,1,1,0,0,1,1,0,1,0,1".formatted(i));
        }

        String section = CoverageReport.render(csv, GREEN);
        section = section.substring(section.indexOf("## Least covered classes"));

        assertThat(section).contains("| util.C00 | 50.0 | 1 |", "| util.C14 | 50.0 | 1 |");
        assertThat(section).doesNotContain("util.C15");
        assertThat(section.indexOf("util.C00")).isLessThan(section.indexOf("util.C01"));
    }

    @Test
    void showsFailureBannerOnlyWhenTestsFailed() {
        String red = CoverageReport.render(CSV, new TestTotals(10, 2, 0));
        String green = CoverageReport.render(CSV, GREEN);

        assertThat(red).contains("**Warning: 2 tests failed in this run.**");
        assertThat(red).contains("Tests: 10 run, 2 failed, 0 skipped.");
        assertThat(green).doesNotContain("Warning:");
    }

    @Test
    void readsSurefireXml(@TempDir Path reports) throws IOException {
        String suite = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<testsuite name=\"x\" tests=\"3\" failures=\"1\" errors=\"1\" skipped=\"1\"></testsuite>";
        Files.writeString(reports.resolve("TEST-a.xml"), suite);
        Files.writeString(reports.resolve("TEST-b.xml"), suite);
        Files.writeString(reports.resolve("a.txt"), "Tests run: 99");

        assertThat(CoverageReport.readSurefire(reports)).isEqualTo(new TestTotals(6, 4, 2));
    }

    /**
     * The pre-commit hook reads the totals line from stdout, so its exact shape is a contract.
     */
    @Test
    void mainWritesReportAndPrintsTotalsLine(@TempDir Path dir) throws IOException {
        Path csv = dir.resolve("jacoco.csv");
        Files.write(csv, CSV);
        Path reports = Files.createDirectory(dir.resolve("surefire-reports"));
        Files.writeString(reports.resolve("TEST-a.xml"),
                "<testsuite tests=\"7\" failures=\"1\" errors=\"0\" skipped=\"2\"></testsuite>");
        Path out = dir.resolve("out/coverage.md");
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream saved = System.out;

        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            CoverageReport.main(new String[]{csv.toString(), reports.toString(), out.toString()});
        } finally {
            System.setOut(saved);
        }

        assertThat(captured.toString(StandardCharsets.UTF_8).strip()).isEqualTo("TESTS run=7 failed=1 skipped=2");
        assertThat(Files.readString(out, StandardCharsets.UTF_8)).startsWith("# Test coverage\n");
    }
}
