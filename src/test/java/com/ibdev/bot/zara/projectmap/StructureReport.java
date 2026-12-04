package com.ibdev.bot.zara.projectmap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Renders {@code project-map/generated/structure.md}: every package of {@code src/main/java} and
 * {@code src/test/java} with its source files and the first sentence of each type's Javadoc.
 * Run by the pre-commit hook:
 * {@code java -cp target/test-classes com.ibdev.bot.zara.projectmap.StructureReport <projectDir> <out.md>}.
 */
public final class StructureReport {

    /**
     * A top-level type declaration: it starts a line (nested types are indented).
     */
    private static final Pattern TOP_LEVEL_TYPE = Pattern.compile(
            "(?m)^(?:(?:public|protected|private|abstract|final|sealed|non-sealed|static|strictfp)\\s+)*"
                    + "(?:class|interface|enum|record|@interface)\\s");

    /**
     * An annotation, optionally with arguments. Parentheses may appear inside string literals of the
     * arguments ({@code @Tag(description = "… (local only)")}) but not nested outside them.
     */
    private static final Pattern ANNOTATION = Pattern.compile(
            "@[\\w.]+(?:\\s*\\((?:\"(?:[^\"\\\\]|\\\\.)*\"|[^()\"])*\\))?");

    private static final Pattern INLINE_TAG = Pattern.compile("\\{@(?:code|link|linkplain|literal)\\s+([^}]*)}");

    private StructureReport() {
    }

    public static void main(String[] args) throws IOException {
        MapText.writeUtf8(Path.of(args[1]), render(Path.of(args[0])));
    }

    /**
     * Renders the page for the project rooted at {@code projectDir}.
     */
    static String render(Path projectDir) throws IOException {
        StringBuilder md = new StringBuilder();
        md.append("# Project structure\n\n");
        md.append(MapText.GENERATED_NOTE).append("\n\n");
        md.append("Packages are relative to `").append(MapText.BASE_PACKAGE)
                .append("`. Each entry is one source file with the first sentence of its type Javadoc.\n\n");
        appendSection(md, "Main (src/main/java)", projectDir.resolve("src/main/java"));
        appendSection(md, "Test (src/test/java)", projectDir.resolve("src/test/java"));
        return md.toString();
    }

    private static void appendSection(StringBuilder md, String title, Path sourceRoot) throws IOException {
        md.append("## ").append(title).append("\n\n");
        if (!Files.isDirectory(sourceRoot)) {
            return;
        }
        SortedMap<String, SortedMap<String, String>> packages = new TreeMap<>();
        try (Stream<Path> files = Files.walk(sourceRoot)) {
            List<Path> sources = files
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("package-info.java"))
                    .toList();
            for (Path source : sources) {
                String packageName = sourceRoot.relativize(source.getParent()).toString().replace('\\', '/').replace('/', '.');
                String typeName = source.getFileName().toString().replaceFirst("\\.java$", "");
                packages.computeIfAbsent(MapText.relativePackage(packageName), k -> new TreeMap<>())
                        .put(typeName, typeSummary(source));
            }
        }
        for (Map.Entry<String, SortedMap<String, String>> pkg : packages.entrySet()) {
            md.append("### ").append(pkg.getKey()).append("\n\n");
            pkg.getValue().forEach((type, summary) -> {
                md.append("- `").append(type).append('`');
                if (!summary.isEmpty()) {
                    md.append(": ").append(summary);
                }
                md.append('\n');
            });
            md.append('\n');
        }
    }

    /**
     * First sentence of the Javadoc attached to the file's top-level type, or {@code ""}. The block
     * counts as attached only when nothing but annotations and whitespace separates it from the
     * declaration, so a file-header comment above {@code package} is not taken for a description.
     */
    private static String typeSummary(Path source) {
        String code;
        try {
            code = Files.readString(source, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Matcher declaration = TOP_LEVEL_TYPE.matcher(code);
        if (!declaration.find()) {
            return "";
        }
        String head = code.substring(0, declaration.start());
        int start = head.lastIndexOf("/**");
        int end = head.lastIndexOf("*/");
        if (start < 0 || end < start) {
            return "";
        }
        String between = ANNOTATION.matcher(head.substring(end + 2)).replaceAll("");
        if (!between.isBlank()) {
            return "";
        }
        return firstSentence(head.substring(start, end + 2));
    }

    /**
     * First sentence of a Javadoc block: comment markers and block tags dropped, whitespace
     * collapsed, {@code {@code x}}-style inline tags unwrapped, cut after the first {@code ". "}.
     */
    static String firstSentence(String javadocBlock) {
        String body = javadocBlock.strip();
        if (body.startsWith("/**")) {
            body = body.substring(3);
        }
        if (body.endsWith("*/")) {
            body = body.substring(0, body.length() - 2);
        }
        StringBuilder text = new StringBuilder();
        for (String line : body.split("\n")) {
            String content = line.strip();
            if (content.startsWith("*")) {
                content = content.substring(1).strip();
            }
            if (content.startsWith("@")) {
                break;
            }
            text.append(content).append(' ');
        }
        String sentence = INLINE_TAG.matcher(text.toString().replaceAll("\\s+", " ").strip()).replaceAll("$1");
        int stop = sentence.indexOf(". ");
        return stop < 0 ? sentence : sentence.substring(0, stop + 1);
    }
}
