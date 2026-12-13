package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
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
 * Feature 241 US1 (SC-001/SC-002a/SC-002b): the modern-syntax recall fix and the routing-parity gate.
 *
 * <ul>
 *   <li>T014/SC-001 — a fixture mirroring the originating defect (pattern-matching {@code switch} +
 *       {@code List.getFirst()} + sealed) is emitted as a typed {@code java.class:*} artifact with NO
 *       {@code PARSE_FAILURE} when parsed at a modern level.</li>
 *   <li>T016/SC-002a — at a pinned Java 17 level, routing through {@link ParseService} yields the
 *       byte-identical artifact id-set to the standalone (local JAVA_17 parser) path.</li>
 *   <li>T017/SC-002b — raising the level changes the set ONLY by the enumerated modern-syntax fixture
 *       (the class that failed at 17 now recovers); the legacy class is unchanged at both levels.</li>
 * </ul>
 */
class ModernSyntaxRecallTest {

    private static final String MODERN = """
            package com.acme.svc;
            import java.util.List;
            public sealed class SourceFragmentService permits Nothing {
                String describe(Object shape) {
                    return switch (shape) {
                        case Integer i -> "int:" + i;
                        case String s -> "str:" + s;
                        default -> "other";
                    };
                }
                String first(List<String> xs) { return xs.getFirst(); }
            }
            non-sealed class Nothing extends SourceFragmentService {}
            """;

    private static final String LEGACY = """
            package com.acme.svc;
            public class LegacyService {
                int add(int a, int b) { return a + b; }
            }
            """;

    private ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of("target/**"), Map.of(),
                List.of(), Map.of("java", List.of("src/main/java")), "hash");
    }

    private Path writeSources(Path project) throws IOException {
        Path sourceRoot = project.resolve("src/main/java/com/acme/svc");
        Files.createDirectories(sourceRoot);
        Files.writeString(sourceRoot.resolve("SourceFragmentService.java"), MODERN);
        Files.writeString(sourceRoot.resolve("LegacyService.java"), LEGACY);
        return project;
    }

    private static ParseService pinned(int major) {
        // No profile/maven signal in this run state; pass the desired level via the Maven tier input.
        return ParseService.forRun(ParseRunState.create(),
                new ProjectProfile("t", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(), "h"),
                Optional.of(major), 25, "hash");
    }

    private List<String> classIds(List<Artifact> artifacts) {
        return artifacts.stream().map(Artifact::id).filter(id -> id.startsWith("java.class:")).sorted().toList();
    }

    @Test
    void modernSyntaxIsTypedIndexedAtJava21WithNoParseFailure(@TempDir Path project) throws IOException {
        writeSources(project);

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, pinned(21));

        assertThat(classIds(result.artifacts()))
                .contains("java.class:com.acme.svc.SourceFragmentService");
        assertThat(result.diagnostics())
                .noneMatch(d -> d.code().equals(JavaExtractionDiagnosticCodes.PARSE_FAILURE)
                        && String.valueOf(d.details().get("path")).contains("SourceFragmentService"));
    }

    @Test
    void modernSyntaxFailsToParseAtJava17AndEmitsRecallMiss(@TempDir Path project) throws IOException {
        writeSources(project);

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, pinned(17));

        // At Java 17 the sealed/permits + pattern switch fixture fails to parse: no typed class artifact...
        assertThat(classIds(result.artifacts()))
                .doesNotContain("java.class:com.acme.svc.SourceFragmentService")
                .contains("java.class:com.acme.svc.LegacyService");
        // ...and the recall-miss diagnostic fires keyed by FQN (FR-013).
        assertThat(result.diagnostics())
                .anySatisfy(d -> {
                    assertThat(d.code()).isEqualTo("java.recall.typed-miss");
                    assertThat(d.details()).containsEntry("fqn", "com.acme.svc.SourceFragmentService");
                });
    }

    @Test
    void fixedLevelParityRoutedVsStandaloneAreByteIdentical(@TempDir Path project) throws IOException {
        writeSources(project);

        // Standalone path = no ParseService = local JAVA_17 parser (the pre-routing baseline).
        List<String> standalone = classIds(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true).artifacts());
        // Routed through ParseService pinned at the same Java 17 level.
        List<String> routed = classIds(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, pinned(17)).artifacts());

        assertThat(routed).isEqualTo(standalone);
    }

    @Test
    void levelBumpDiffIsExactlyTheModernFixture(@TempDir Path project) throws IOException {
        writeSources(project);

        List<String> atJava17 = classIds(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, pinned(17)).artifacts());
        List<String> atJava21 = classIds(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, pinned(21)).artifacts());

        // The ONLY enumerated recovered artifacts are the modern fixture's two top-level types.
        assertThat(atJava21).containsAll(atJava17);
        assertThat(atJava21).containsExactlyInAnyOrderElementsOf(java.util.stream.Stream.concat(
                atJava17.stream(),
                java.util.stream.Stream.of(
                        "java.class:com.acme.svc.Nothing",
                        "java.class:com.acme.svc.SourceFragmentService")).distinct().toList());
    }
}
