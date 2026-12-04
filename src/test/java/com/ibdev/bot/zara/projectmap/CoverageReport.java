package com.ibdev.bot.zara.projectmap;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Renders {@code project-map/generated/coverage.md} from JaCoCo's {@code jacoco.csv} and the
 * Surefire XML reports of the same run. Run by the pre-commit hook after {@code mvnw test}:
 * {@code java -cp target/test-classes com.ibdev.bot.zara.projectmap.CoverageReport <jacoco.csv> <surefire-reports> <out.md>}.
 */
public final class CoverageReport {

    /**
     * How many classes the least-covered table shows.
     */
    private static final int LEAST_COVERED_LIMIT = 15;

    private CoverageReport() {
    }

    /**
     * Test outcome of the run the coverage comes from; {@code failed} counts failures and errors.
     */
    public record TestTotals(int run, int failed, int skipped) {
    }

    /**
     * Missed/covered pair of one JaCoCo counter.
     */
    private record Counter(long missed, long covered) {

        long total() {
            return missed + covered;
        }

        Counter plus(Counter other) {
            return new Counter(missed + other.missed, covered + other.covered);
        }

        double ratio() {
            return total() == 0 ? 0 : (double) covered / total();
        }
    }

    /**
     * One class row of {@code jacoco.csv}, with the counters the report uses.
     */
    private record ClassRow(String packageName, String className, Counter instructions, Counter branches,
                            Counter lines, Counter methods) {

        static ClassRow parse(String csvLine) {
            String[] f = csvLine.split(",", -1);
            return new ClassRow(f[1], f[2], counter(f, 3), counter(f, 5), counter(f, 7), counter(f, 11));
        }

        private static Counter counter(String[] fields, int missedIndex) {
            return new Counter(Long.parseLong(fields[missedIndex]), Long.parseLong(fields[missedIndex + 1]));
        }

        String displayName() {
            String pkg = MapText.relativePackage(packageName);
            return pkg.equals("(root)") ? className : pkg + "." + className;
        }
    }

    /**
     * Writes the report and prints {@code TESTS run=<n> failed=<n> skipped=<n>}, the line the
     * pre-commit hook copies into {@code status.md}.
     */
    public static void main(String[] args) throws IOException {
        List<String> csv = Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8);
        TestTotals totals = readSurefire(Path.of(args[1]));
        MapText.writeUtf8(Path.of(args[2]), render(csv, totals));
        System.out.println("TESTS run=" + totals.run() + " failed=" + totals.failed() + " skipped=" + totals.skipped());
    }

    /**
     * Sums the root {@code <testsuite>} attributes of every {@code TEST-*.xml} in the Surefire
     * reports directory.
     */
    static TestTotals readSurefire(Path reportsDir) throws IOException {
        int run = 0;
        int failed = 0;
        int skipped = 0;
        try (Stream<Path> files = Files.list(reportsDir)) {
            List<Path> suites = files
                    .filter(p -> p.getFileName().toString().matches("TEST-.*\\.xml"))
                    .sorted()
                    .toList();
            for (Path suite : suites) {
                Element root = parse(suite);
                run += intAttribute(root, "tests");
                failed += intAttribute(root, "failures") + intAttribute(root, "errors");
                skipped += intAttribute(root, "skipped");
            }
        }
        return new TestTotals(run, failed, skipped);
    }

    /**
     * Parses one Surefire report with external entities disabled.
     */
    private static Element parse(Path xml) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(xml.toFile()).getDocumentElement();
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Unreadable Surefire report " + xml, e);
        }
    }

    private static int intAttribute(Element element, String name) {
        String value = element.getAttribute(name);
        return value.isEmpty() ? 0 : Integer.parseInt(value);
    }

    /**
     * Renders the markdown page from the CSV lines (header first) and the test totals.
     */
    static String render(List<String> jacocoCsvLines, TestTotals totals) {
        List<ClassRow> rows = jacocoCsvLines.stream()
                .skip(1)
                .filter(line -> !line.isBlank())
                .map(ClassRow::parse)
                .toList();

        StringBuilder md = new StringBuilder();
        md.append("# Test coverage\n\n");
        md.append(MapText.GENERATED_NOTE).append("\n\n");
        md.append("Hermetic run: excludes ZaraBotApplicationTests (Docker) and ZaraApiClientTest (network).\n\n");
        if (totals.failed() > 0) {
            md.append("**Warning: ").append(totals.failed()).append(" tests failed in this run.**\n\n");
        }
        md.append("Tests: ").append(totals.run()).append(" run, ").append(totals.failed()).append(" failed, ")
                .append(totals.skipped()).append(" skipped.\n\n");

        appendTotals(md, rows);
        appendPackages(md, rows);
        appendLeastCovered(md, rows);
        return md.toString();
    }

    private static void appendTotals(StringBuilder md, List<ClassRow> rows) {
        md.append("## Totals\n\n| Counter | Covered | Total | % |\n|---|---|---|---|\n");
        appendTotalRow(md, "INSTRUCTION", sum(rows.stream().map(ClassRow::instructions)));
        appendTotalRow(md, "BRANCH", sum(rows.stream().map(ClassRow::branches)));
        appendTotalRow(md, "LINE", sum(rows.stream().map(ClassRow::lines)));
        appendTotalRow(md, "METHOD", sum(rows.stream().map(ClassRow::methods)));
        md.append('\n');
    }

    private static void appendTotalRow(StringBuilder md, String name, Counter counter) {
        md.append("| ").append(name).append(" | ").append(counter.covered()).append(" | ").append(counter.total())
                .append(" | ").append(MapText.percent(counter.covered(), counter.total())).append(" |\n");
    }

    private static void appendPackages(StringBuilder md, List<ClassRow> rows) {
        Map<String, Counter> lines = new TreeMap<>();
        Map<String, Counter> branches = new TreeMap<>();
        for (ClassRow row : rows) {
            String pkg = MapText.relativePackage(row.packageName());
            lines.merge(pkg, row.lines(), Counter::plus);
            branches.merge(pkg, row.branches(), Counter::plus);
        }
        md.append("## By package\n\n| Package | Line % | Branch % | Lines |\n|---|---|---|---|\n");
        lines.forEach((pkg, line) -> {
            Counter branch = branches.get(pkg);
            md.append("| ").append(pkg).append(" | ").append(MapText.percent(line.covered(), line.total()))
                    .append(" | ").append(MapText.percent(branch.covered(), branch.total()))
                    .append(" | ").append(line.total()).append(" |\n");
        });
        md.append('\n');
    }

    private static void appendLeastCovered(StringBuilder md, List<ClassRow> rows) {
        md.append("## Least covered classes\n\n| Class | Line % | Lines missed |\n|---|---|---|\n");
        rows.stream()
                .filter(row -> row.lines().total() > 0)
                .sorted(Comparator.comparingDouble((ClassRow row) -> row.lines().ratio())
                        .thenComparing(ClassRow::displayName))
                .limit(LEAST_COVERED_LIMIT)
                .forEach(row -> md.append("| ").append(row.displayName()).append(" | ")
                        .append(MapText.percent(row.lines().covered(), row.lines().total()))
                        .append(" | ").append(row.lines().missed()).append(" |\n"));
    }

    private static Counter sum(Stream<Counter> counters) {
        return counters.reduce(new Counter(0, 0), Counter::plus);
    }
}
