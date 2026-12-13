package io.effective.retrieval.plugin.annotationentrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (FR-010/FR-025b) — the configured-entrypoint consumer and an oversized file.
 *
 * <p>The last consumer of the parse seam without its own refusal test. Like the endpoint and
 * scheduling extractors it returns empty for a parse failure and a size refusal alike, so the guard
 * changes no output; what is pinned is that a refused file yields nothing here and costs no scan.
 *
 * <p><b>This test could not fail when it was first written, and the fix is instructive.</b> Its
 * profile configured only the {@code java-parse} block, so {@code AnnotationEntrypointConfig} was
 * EMPTY and {@code extract} returned at its unconfigured guard — before the source roots were
 * walked, before a file was opened, before the parse seam was reached. The refused file "contributed
 * no entrypoint" because the extractor was switched off, not because the file was refused. Proven by
 * throwing from just past that guard: this test stayed green while its sibling went red.
 *
 * <p>So the annotation is configured now, and the refusal case is paired with a POSITIVE CONTROL —
 * the same source under the cap, which must produce exactly one artifact. Without the control,
 * "empty" is still the only outcome the fixture can produce and the assertion means nothing.
 */
class AnnotationEntrypointOversizedRefusalTest {

    private static final String SOURCE = """
            package app;

            public class Handler {
                @MyEntrypoint
                public void handle() {
                }
            }
            """;

    /** The same profile shape both ways — only the size cap differs between the two cases. */
    private static ProjectProfile profile(Path root, int parseMaxFileBytes) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, Map.of(
                                "parseUncacheMinBytes", 2_048,
                                "parseMaxFileBytes", parseMaxFileBytes),
                        "annotation-entrypoint", Map.of("annotations", List.of("MyEntrypoint"))),
                List.of(), Map.of(), "gen-1");
    }

    private static List<Artifact> extract(Path root, ProjectProfile profile, ParseService parseService) {
        return new AnnotationEntrypointArtifactExtractor()
                .extract(root, profile, path -> true, diagnostic -> { }, parseService);
    }

    @Test
    void aConfiguredEntrypointUnderTheCapIsExtracted(@TempDir Path root) throws IOException {
        Path file = root.resolve("src/main/java/app/Handler.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, SOURCE);

        ProjectProfile profile = profile(root, 1_048_576);
        ParseService parseService = ParseService.forRun(ParseRunState.create(), profile,
                Optional.of(17), 25, "gen-1");

        assertThat(extract(root, profile, parseService))
                .as("the POSITIVE CONTROL: this fixture and this profile do produce an entrypoint, so "
                        + "the refusal case's empty result is a contrast and not the only possible outcome")
                .hasSize(1);
    }

    @Test
    void anOversizedConfiguredEntrypointFileIsDeclinedNotMisreported(@TempDir Path root) throws IOException {
        Path file = root.resolve("src/main/java/app/Handler.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, SOURCE + "// " + "x".repeat(8_000));

        ProjectProfile profile = profile(root, 4_096);
        ParseService parseService = ParseService.forRun(ParseRunState.create(), profile,
                Optional.of(17), 25, "gen-1");

        List<Artifact> artifacts = extract(root, profile, parseService);

        assertThat(artifacts)
                .as("a refused file contributes no configured entrypoint")
                .isEmpty();
        assertThat(io.effective.retrieval.javaparse.SourceNeedles
                        .scan(file, parseService.parseMaxFileBytes(), "MyEntrypoint").bytesRead())
                .as("and the byte scan reads nothing on the way to a refusal (FR-025b)")
                .isZero();
    }
}
