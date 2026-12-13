package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T016 (US4, G7) — two reactor poms resolving to the SAME {@code build.maven.module} GA yield a single,
 * deterministic FIRST-WINS (sorted modulePath) artifact + a {@code maven.duplicate_module_ga} WARN; no silent
 * last-wins, no duplicate id.
 */
class MavenModuleArtifactExtractorDuplicateTest {

    private final MavenModuleArtifactExtractor extractor = new MavenModuleArtifactExtractor();

    @Test
    void duplicateGaCollapsesToFirstWinsWithDiagnostic() {
        MavenModuleArtifactExtractor.Result result =
                extractor.extractWithDiagnostics(Path.of("src/test/resources", "dupga"));

        List<Artifact> dupChild = result.artifacts().stream()
                .filter(a -> a.id().equals("build.maven.module:org.dup:dup-child")).toList();
        assertThat(dupChild).hasSize(1); // exactly one, no last-wins duplicate
        // first-wins by sorted modulePath: "alpha" < "beta".
        assertThat(dupChild.get(0).fields().get("modulePath")).isEqualTo("alpha");

        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("maven.duplicate_module_ga");
        // No duplicate ids overall.
        assertThat(Artifact.detectCollisions(result.artifacts())).isEmpty();
    }
}
