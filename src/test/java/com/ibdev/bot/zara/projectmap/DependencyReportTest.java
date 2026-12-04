package com.ibdev.bot.zara.projectmap;

import com.ibdev.bot.zara.projectmap.DependencyReport.Dependency;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

/**
 * The dependencies page of the project map: direct dependencies parsed from
 * {@code mvn dependency:tree} text output plus the version overrides kept in pom properties.
 */
class DependencyReportTest {

    @Test
    void parsesFivePartCoordinate() {
        List<Dependency> direct = DependencyReport.directDependencies(List.of(
                "+- org.springframework.boot:spring-boot-starter-web:jar:4.2.0:compile"));

        assertThat(direct).containsExactly(
                new Dependency("org.springframework.boot", "spring-boot-starter-web", "4.2.0", "compile"));
    }

    @Test
    void parsesSixPartCoordinateWithClassifier() {
        List<Dependency> direct = DependencyReport.directDependencies(List.of(
                "\\- org.jacoco:org.jacoco.agent:jar:runtime:0.8.16:test"));

        assertThat(direct).containsExactly(new Dependency("org.jacoco", "org.jacoco.agent", "0.8.16", "test"));
    }

    @Test
    void stripsOptionalMarker() {
        List<Dependency> direct = DependencyReport.directDependencies(List.of(
                "+- org.projectlombok:lombok:jar:1.18.42:compile (optional)"));

        assertThat(direct).containsExactly(new Dependency("org.projectlombok", "lombok", "1.18.42", "compile"));
    }

    @Test
    void ignoresTransitiveLinesAndRoot() {
        List<Dependency> direct = DependencyReport.directDependencies(List.of(
                "com.ibdev.bot:zara:jar:1.1.0",
                "|  +- x:y:jar:1:compile",
                "   \\- x:z:jar:1:compile"));

        assertThat(direct).isEmpty();
    }

    @Test
    void readsVersionPropertiesExceptJava() {
        String pom = """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <properties>
                        <java.version>21</java.version>
                        <selenium.version>4.54.0</selenium.version>
                        <tomcat.version>11.0.29</tomcat.version>
                        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                    </properties>
                </project>
                """;

        assertThat(DependencyReport.versionProperties(pom))
                .containsExactly(entry("selenium.version", "4.54.0"), entry("tomcat.version", "11.0.29"));
    }

    @Test
    void rendersSortedTableAndPointsToFullTree() {
        SortedMap<String, String> properties = new TreeMap<>();
        properties.put("selenium.version", "4.54.0");
        List<Dependency> direct = List.of(
                new Dependency("org.springframework.boot", "spring-boot-starter-web", "4.2.0", "compile"),
                new Dependency("com.h2database", "h2", "2.4.240", "test"));

        String md = DependencyReport.render(direct, properties);

        assertThat(md).contains("| org.springframework.boot:spring-boot-starter-web | 4.2.0 | compile |");
        assertThat(md.indexOf("com.h2database:h2")).isLessThan(md.indexOf("org.springframework.boot:spring-boot-starter-web"));
        assertThat(md).contains("## Version properties (pom.xml)");
        assertThat(md).contains("| selenium.version | 4.54.0 |");
        assertThat(md).contains("Full tree: [dependencies.txt](dependencies.txt).");
    }
}
