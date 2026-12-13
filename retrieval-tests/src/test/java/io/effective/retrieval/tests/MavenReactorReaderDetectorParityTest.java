package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.MavenProjectRootDetector;
import io.effective.retrieval.plugin.maven.MavenReactorReader;
import io.effective.retrieval.plugin.maven.ReactorModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T011a (US1, Gate 2.5 planner-decision-1) — because the plugin's {@link MavenReactorReader} RE-IMPLEMENTS
 * (does not reuse) the core {@link MavenProjectRootDetector} hardened-parse + cycle-guard + path-escape
 * semantics, this parity test runs the SAME nested-reactor fixture set through BOTH and asserts IDENTICAL
 * module discovery, identical {@code ../evil} path-escape rejection, and identical cycle termination. It pins
 * that a future JAXP/security change cannot make the two parsers silently diverge (the O-1 "no hardening
 * drift" goal that the in-plugin safe-parse test alone only half-pins).
 */
class MavenReactorReaderDetectorParityTest {

    private final MavenReactorReader reader = new MavenReactorReader();
    private final MavenProjectRootDetector detector = new MavenProjectRootDetector();

    @Test
    void identicalModuleDiscoveryOnAThreeLevelNestedReactor(@TempDir Path root) throws IOException {
        // root → {api, test-suite}; test-suite → {module, performance}; test-suite/module → {core}
        writePom(root, modules("org.x", "x", "api", "test-suite"));
        writeModulePom(root, "api", leaf("org.x", "api"));
        writeModulePom(root, "test-suite", modules("org.x", "ts", "module", "performance"));
        writeModulePom(root, "test-suite/performance", leaf("org.x", "perf"));
        writeModulePom(root, "test-suite/module", modules("org.x", "tsm", "core"));
        writeModulePom(root, "test-suite/module/core", leaf("org.x", "core"));

        List<String> detectorModules = detector.detect(root).modules();
        List<String> readerNonRoot = reader.read(root).poms().stream()
                .map(MavenReactorReader.ParsedPom::modulePath)
                .filter(p -> !"root".equals(p))
                .sorted()
                .toList();

        assertThat(readerNonRoot).containsExactlyElementsOf(detectorModules);
        assertThat(readerNonRoot).containsExactlyInAnyOrder(
                "api", "test-suite", "test-suite/performance", "test-suite/module",
                "test-suite/module/core");
    }

    @Test
    void identicalPathEscapeRejection(@TempDir Path root) throws IOException {
        writePom(root, modules("org.x", "x", "../evil"));

        List<String> detectorModules = detector.detect(root).modules();
        List<String> readerNonRoot = reader.read(root).poms().stream()
                .map(MavenReactorReader.ParsedPom::modulePath)
                .filter(p -> !"root".equals(p))
                .sorted()
                .toList();

        // Both reject the escaping module: neither discovers anything outside the root.
        assertThat(detectorModules).isEmpty();
        assertThat(readerNonRoot).isEmpty();
    }

    @Test
    void identicalCycleTermination(@TempDir Path root) throws IOException {
        writePom(root, modules("org.x", "x", "a"));
        writeModulePom(root, "a", modules("org.x", "a", "."));

        ReactorModel model = reader.read(root); // must terminate (no SO)
        List<String> readerNonRoot = model.poms().stream()
                .map(MavenReactorReader.ParsedPom::modulePath)
                .filter(p -> !"root".equals(p))
                .sorted()
                .toList();
        List<String> detectorModules = detector.detect(root).modules();

        assertThat(readerNonRoot).containsExactlyElementsOf(detectorModules);
        assertThat(readerNonRoot).containsExactly("a");
    }

    private static String modules(String groupId, String artifactId, String... modules) {
        StringBuilder sb = new StringBuilder("<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n");
        sb.append("  <groupId>").append(groupId).append("</groupId>\n");
        sb.append("  <artifactId>").append(artifactId).append("</artifactId>\n");
        sb.append("  <version>1.0</version>\n  <modules>\n");
        for (String module : modules) {
            sb.append("    <module>").append(module).append("</module>\n");
        }
        sb.append("  </modules>\n</project>");
        return sb.toString();
    }

    private static String leaf(String groupId, String artifactId) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n"
                + "  <groupId>" + groupId + "</groupId>\n"
                + "  <artifactId>" + artifactId + "</artifactId>\n"
                + "  <version>1.0</version>\n</project>";
    }

    private static void writePom(Path dir, String xml) throws IOException {
        Files.writeString(dir.resolve("pom.xml"), xml);
    }

    private static void writeModulePom(Path root, String modulePath, String xml) throws IOException {
        Path dir = Files.createDirectories(root.resolve(modulePath));
        Files.writeString(dir.resolve("pom.xml"), xml);
    }
}
