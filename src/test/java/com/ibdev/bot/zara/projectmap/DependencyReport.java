package com.ibdev.bot.zara.projectmap;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Renders {@code project-map/generated/dependencies.md}: the direct dependencies from
 * {@code mvn dependency:tree} text output and the version overrides kept in the pom's
 * {@code <properties>}. The full tree is committed next to it as {@code dependencies.txt}.
 * Run by the pre-commit hook:
 * {@code java -cp target/test-classes com.ibdev.bot.zara.projectmap.DependencyReport <dependency-tree.txt> <pom.xml> <out.md>}.
 */
public final class DependencyReport {

    private static final String OPTIONAL_SUFFIX = " (optional)";

    private DependencyReport() {
    }

    /**
     * One direct dependency as resolved by Maven.
     */
    public record Dependency(String groupId, String artifactId, String version, String scope) {

        String coordinate() {
            return groupId + ":" + artifactId;
        }
    }

    public static void main(String[] args) throws IOException {
        List<String> tree = Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8);
        String pom = Files.readString(Path.of(args[1]), StandardCharsets.UTF_8);
        MapText.writeUtf8(Path.of(args[2]), render(directDependencies(tree), versionProperties(pom)));
    }

    /**
     * Depth-1 entries of the tree ({@code +- } or {@code \- } at column 0), in
     * {@code group:artifact:type[:classifier]:version:scope} form; the root line and transitive
     * entries are skipped.
     */
    static List<Dependency> directDependencies(List<String> treeLines) {
        List<Dependency> direct = new ArrayList<>();
        for (String line : treeLines) {
            if (!line.startsWith("+- ") && !line.startsWith("\\- ")) {
                continue;
            }
            String coordinate = line.substring(3).strip();
            if (coordinate.endsWith(OPTIONAL_SUFFIX)) {
                coordinate = coordinate.substring(0, coordinate.length() - OPTIONAL_SUFFIX.length());
            }
            String[] parts = coordinate.split(":");
            if (parts.length == 5 || parts.length == 6) {
                direct.add(new Dependency(parts[0], parts[1], parts[parts.length - 2], parts[parts.length - 1]));
            }
        }
        return direct;
    }

    /**
     * The pom's {@code <properties>} entries named {@code *.version}, except {@code java.version}
     * (the language level, not a dependency).
     */
    static SortedMap<String, String> versionProperties(String pomXml) {
        SortedMap<String, String> versions = new TreeMap<>();
        Element project = parsePom(pomXml);
        for (Node section = project.getFirstChild(); section != null; section = section.getNextSibling()) {
            if (section instanceof Element element && element.getTagName().equals("properties")) {
                for (Node property = element.getFirstChild(); property != null; property = property.getNextSibling()) {
                    if (property instanceof Element entry && entry.getTagName().endsWith(".version")
                            && !entry.getTagName().equals("java.version")) {
                        versions.put(entry.getTagName(), entry.getTextContent().strip());
                    }
                }
            }
        }
        return versions;
    }

    private static Element parsePom(String pomXml) {
        try {
            return MapText.documentBuilder().parse(new InputSource(new StringReader(pomXml))).getDocumentElement();
        } catch (SAXException | IOException e) {
            throw new IllegalArgumentException("Unreadable pom.xml", e);
        }
    }

    /**
     * Renders the page: direct dependencies sorted by {@code group:artifact}, then the version
     * properties.
     */
    static String render(List<Dependency> direct, SortedMap<String, String> versionProperties) {
        StringBuilder md = new StringBuilder();
        md.append("# Dependencies\n\n");
        md.append(MapText.GENERATED_NOTE).append("\n\n");
        md.append("Direct dependencies as resolved by `mvn dependency:tree`. Versions come from the Spring Boot BOM ")
                .append("unless a property below overrides them.\n\n");
        md.append("Full tree: [dependencies.txt](dependencies.txt).\n\n");
        md.append("## Direct dependencies\n\n| Dependency | Version | Scope |\n|---|---|---|\n");
        direct.stream()
                .sorted(Comparator.comparing(Dependency::coordinate))
                .forEach(dependency -> md.append("| ").append(dependency.coordinate()).append(" | ")
                        .append(dependency.version()).append(" | ").append(dependency.scope()).append(" |\n"));
        md.append("\n## Version properties (pom.xml)\n\n| Property | Value |\n|---|---|\n");
        versionProperties.forEach((name, value) -> md.append("| ").append(name).append(" | ").append(value).append(" |\n"));
        return md.toString();
    }
}
