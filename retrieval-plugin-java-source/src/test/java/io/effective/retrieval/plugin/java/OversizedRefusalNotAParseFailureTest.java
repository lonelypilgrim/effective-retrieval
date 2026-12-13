package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T038/T041, FR-010) — the java-source extractor must not call a size refusal a syntax
 * error.
 *
 * <p><b>Why this is a unit test and not an integration one.</b> The integration test for this
 * behaviour was written first and was found NOT to discriminate: removing the guard from this
 * extractor left it green. Rather than trust a negative that a sabotage could not turn red, the
 * assertion moved down to the extractor itself, where the diagnostic list is returned directly and
 * nothing between here and the assertion can absorb it. The sabotage now fails this test, which is
 * the only reason to believe it is checking anything.
 */
class OversizedRefusalNotAParseFailureTest {

    /**
     * Both size keys are set together. Setting only the cap below the default uncache threshold is an
     * inverted pair, which the settings reader correctly rejects by restoring BOTH defaults (FR-012a)
     * — this test's first draft did exactly that and silently measured the default cap instead.
     */
    private static ProjectProfile profile(Path root, long capBytes) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, Map.of(
                        "parseUncacheMinBytes", capBytes == 0 ? 65_536L : Math.max(1L, capBytes / 2),
                        "parseMaxFileBytes", capBytes)),
                List.of(), Map.of(), "gen-1");
    }

    @Test
    void aRefusedFileProducesNoParseFailureDiagnostic(@TempDir Path root) throws IOException {
        Path file = root.resolve("src/main/java/app/Generated.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package app;\npublic class Generated {}\n// " + "x".repeat(20_000));

        ProjectProfile profile = profile(root, 4_096);
        ParseService parseService = ParseService.forRun(ParseRunState.create(), profile,
                Optional.of(17), 25, "gen-1");

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(root, profile, path -> true, parseService, null);

        assertThat(result.artifacts())
                .as("a refused file contributes nothing")
                .noneMatch(artifact -> artifact.id().contains("app.Generated"));
        assertThat(result.diagnostics())
                .as("and is never described as unparseable Java (FR-010) — the seam already reported "
                        + "the refusal once, with the cap and the key that changes it")
                .extracting(Diagnostic::message)
                .noneMatch(message -> String.valueOf(message).toLowerCase(Locale.ROOT)
                        .contains("unable to parse"));
    }

    @Test
    void aGenuinelyBrokenFileStillProducesAParseFailureDiagnostic(@TempDir Path root) throws IOException {
        // Positive control: this extractor still reports real syntax errors, so the negative above is
        // about the refusal path and not about the extractor having gone quiet.
        Path file = root.resolve("src/main/java/app/Broken.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package app;\npublic class Broken { this is not java }\n");

        ProjectProfile profile = profile(root, 0);
        ParseService parseService = ParseService.forRun(ParseRunState.create(), profile,
                Optional.of(17), 25, "gen-1");

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(root, profile, path -> true, parseService, null);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .anyMatch(message -> String.valueOf(message).toLowerCase(Locale.ROOT)
                        .contains("unable to parse"));
    }
}
