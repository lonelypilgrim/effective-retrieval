package io.effective.retrieval.plugin.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (FR-010/FR-025b) — an oversized scheduled-job file is declined, not misreported.
 *
 * <p>This extractor returns empty for a parse failure and for a size refusal alike, so the guard it
 * carries changes no output. What this test pins is the pair of properties that matter to an
 * operator and that a future diagnostic on that branch could break: the extractor stays silent about
 * a refused file, and the byte scan does not read a file the seam is going to refuse anyway.
 */
class ScheduledOversizedRefusalTest {

    private static ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, Map.of(
                        "parseUncacheMinBytes", 2_048,
                        "parseMaxFileBytes", 4_096)),
                List.of(), Map.of(), "gen-1");
    }

    @Test
    void anOversizedScheduledFileProducesNoArtifactsAndNoDiagnosticFromThisExtractor(@TempDir Path root)
            throws IOException {
        Path file = root.resolve("src/main/java/app/Jobs.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                package app;

                import org.springframework.scheduling.annotation.Scheduled;

                public class Jobs {
                    @Scheduled(cron = "0 0 3 * * *")
                    public void nightly() {
                    }
                }
                """ + "// " + "x".repeat(8_000));

        ProjectProfile profile = profile(root);
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Artifact> artifacts = new ScheduledMethodArtifactExtractor().extract(root, profile,
                path -> true, diagnostics::add,
                ParseService.forRun(ParseRunState.create(), profile, Optional.of(17), 25, "gen-1"));

        assertThat(artifacts)
                .as("a refused file contributes no scheduled entrypoint")
                .isEmpty();
        assertThat(diagnostics)
                .as("and this extractor says nothing about it — the parse seam already reported the "
                        + "refusal once, with the cap and the key that changes it")
                .isEmpty();
    }

    @Test
    void theByteScanDoesNotReadAFileTheCapWillRefuse(@TempDir Path root) throws IOException {
        // FR-025b at the real call site rather than only in SourceNeedlesTest: the extractor passes
        // the run's cap, so an oversized file costs zero bytes of scanning on the way to a refusal.
        Path file = root.resolve("src/main/java/app/Jobs.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package app;\npublic class Jobs {}\n// " + "x".repeat(8_000));

        ProjectProfile profile = profile(root);
        ParseService parseService = ParseService.forRun(ParseRunState.create(), profile,
                Optional.of(17), 25, "gen-1");

        var scan = io.effective.retrieval.javaparse.SourceNeedles.scan(
                file, parseService.parseMaxFileBytes(), "Scheduled");

        assertThat(scan.skippedForSize()).isTrue();
        assertThat(scan.bytesRead())
                .as("not one byte is read to decide about a file that will be refused for its size")
                .isZero();
    }
}
