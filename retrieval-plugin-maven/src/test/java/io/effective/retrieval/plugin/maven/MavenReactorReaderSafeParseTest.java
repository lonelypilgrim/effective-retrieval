package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T011 (US4, FR-002/Edge: XXE/cycle/escape) — mirror {@code WebXmlSafeParseTest}. The reader neutralizes an
 * XXE/DOCTYPE/billion-laughs pom (diagnostic, NO crash/unbounded read, walk continues), rejects a
 * path-escaping {@code <module>} (diagnostic, NO module), and terminates a {@code <module>} cycle via the
 * {@code visitedModuleRoots} guard. NO new depth cap (F8).
 */
class MavenReactorReaderSafeParseTest {

    private final MavenReactorReader reader = new MavenReactorReader();

    @Test
    void xxeDoctypePomIsNeutralizedAndWalkContinues(@TempDir Path root) throws IOException {
        // Billion-laughs DOCTYPE: a hardened parser must NOT expand entities. The root is still walked.
        Files.writeString(root.resolve("pom.xml"), """
                <?xml version="1.0"?>
                <!DOCTYPE project [
                  <!ENTITY lol "lol">
                  <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;">
                ]>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>&lol2;</artifactId>
                  <version>1.0</version>
                  <modules>
                    <module>safe</module>
                  </modules>
                </project>""");
        Path safe = Files.createDirectories(root.resolve("safe"));
        Files.writeString(safe.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>safe</artifactId>
                  <version>1.0</version>
                </project>""");

        ReactorModel model = reader.read(root);
        // Gate-3 finding H — pin the EXACT neutralization outcome, not merely "no crash":
        // the &lol2; entity reference is NOT expanded (no billion-laughs amplification), so the root's own
        // artifactId is blank/empty (NEVER the expanded "lollollollollol" payload), leaving the root GA
        // unresolvable. The reader still discovers the safe child, with no spurious diagnostic.
        MavenReactorReader.ParsedPom rootPom = model.poms().stream()
                .filter(p -> p.modulePath().equals("root")).findFirst().orElseThrow();
        String rootArtifactId = rootPom.artifactId() == null ? "" : rootPom.artifactId();
        assertThat(rootArtifactId).doesNotContain("lol"); // entity NOT expanded — no amplification
        assertThat(rootArtifactId).isBlank();              // unexpanded reference yields an empty own GA
        assertThat(codes(model.diagnostics())).doesNotContain("maven.dependency_external");
        assertThat(model.poms().stream().map(MavenReactorReader.ParsedPom::modulePath))
                .contains("safe");
    }

    @Test
    void malformedPomYieldsParseFailedDiagnosticAndContinues(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("pom.xml"), "<project><groupId>broken");
        ReactorModel model = reader.read(root);
        assertThat(codes(model.diagnostics())).contains("maven.pom_parse_failed");
    }

    @Test
    void pathEscapingModuleIsRejectedWithNoModule(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <modules>
                    <module>../evil</module>
                  </modules>
                </project>""");
        ReactorModel model = reader.read(root);
        // Only the root is parsed; the escaping module never becomes a ParsedPom.
        assertThat(model.poms()).hasSize(1);
        assertThat(model.poms().get(0).modulePath()).isEqualTo("root");
    }

    @Test
    void moduleCycleTerminatesViaTheVisitedGuard(@TempDir Path root) throws IOException {
        // root → a → a (self-cycle): the visited-guard must terminate without a stack overflow.
        Files.writeString(root.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <modules>
                    <module>a</module>
                  </modules>
                </project>""");
        Path a = Files.createDirectories(root.resolve("a"));
        Files.writeString(a.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>a</artifactId>
                  <version>1.0</version>
                  <modules>
                    <module>.</module>
                  </modules>
                </project>""");
        ReactorModel model = reader.read(root);
        // Deterministic termination: root + a, the cycle does not produce duplicate or infinite poms.
        assertThat(model.poms().stream().map(MavenReactorReader.ParsedPom::modulePath))
                .containsExactlyInAnyOrder("root", "a");
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
