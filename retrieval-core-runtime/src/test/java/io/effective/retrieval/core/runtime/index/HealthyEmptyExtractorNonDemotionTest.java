package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T024, TQ-010 {@code COMPLETED} arm / SC-015 / FR-009) — an extractor that matched files,
 * produced nothing, and did NOT fail is an OBSERVATION, not a violation.
 *
 * <p>This is the cell that stops the feature from being useless. The spec's own measured inventory has
 * six of sixteen domain-declaring default extractors matching files and emitting zero artifacts on a
 * HEALTHY tree — core sees a plugin's declared file-name globs but not its effective read scope — so a
 * per-extractor demotion rule would call nearly every real corpus {@code INVALID}. Demotion is
 * whole-index only.
 */
class HealthyEmptyExtractorNonDemotionTest {

    private static final String PRODUCING = "coverage-producing";
    private static final String MATCHED_BUT_EMPTY = "coverage-matched-but-empty";

    private static IndexingManifest indexHealthyTree(Path root) {
        CoverageFixtures.writeJava(root, "src/app/Alpha.java");
        CoverageFixtures.writeJava(root, "src/app/Beta.java");
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(PRODUCING, List.of("*.java"), "src"),
                        // Its *.java domain matches both files; its read scope is a directory that does
                        // not exist, so it completes with nothing.
                        CoverageFixtures.readingFrom(MATCHED_BUT_EMPTY, List.of("*.java"), "generated"))
                .index(root);
    }

    @Test
    void aMatchedButEmptyCompletedExtractorDoesNotDemoteTheGeneration(@TempDir Path root) {
        IndexingManifest manifest = indexHealthyTree(root);

        assertThat(manifest.artifactCount()).isPositive();
        assertThat(manifest.pluginStatuses()).filteredOn(s -> MATCHED_BUT_EMPTY.equals(s.pluginId()))
                .singleElement()
                .satisfies(status -> {
                    assertThat(status.runStatus()).isEqualTo(PluginRunStatus.COMPLETED);
                    assertThat(status.artifactCount()).isZero();
                });

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(verdict.demotesToInvalid()).isFalse();
        // Byte-identical to the pre-feature aggregate: this generation is exactly as fresh as it was.
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(codes(verdict)).doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void theEmptyExtractorGetsItsOwnWarnAndTheProducingOneDoesNot(@TempDir Path root) {
        IndexingManifest manifest = indexHealthyTree(root);

        List<Diagnostic> warns = CoverageVerdictEvaluator.evaluate(manifest).diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR.equals(d.code()))
                .toList();

        assertThat(warns).singleElement().satisfies(warn -> {
            assertThat(warn.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(warn.details())
                    .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID, MATCHED_BUT_EMPTY)
                    .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_RUN_STATUS, "COMPLETED");
        });
    }

    private static List<String> codes(CoverageVerdictEvaluator.Verdict verdict) {
        return verdict.diagnostics().stream().map(Diagnostic::code).toList();
    }
}
