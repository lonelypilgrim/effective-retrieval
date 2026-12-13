package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T030, TQ-010 {@code FAILED} arm) — the differential twin of
 * {@link HealthyEmptyExtractorNonDemotionTest}.
 *
 * <p>The two tests share one tree and one extractor pair and differ in EXACTLY one respect: whether
 * extractor B completes empty or throws. That is what makes them evidence — an implementation that
 * demoted on "produced nothing" rather than on "recorded a failure" passes one and fails the other,
 * and neither test alone can tell those two implementations apart.
 */
class MultiExtractorFailedDemotionTest {

    private static final String PRODUCING = "coverage-producing";
    private static final String FAILING = "coverage-matched-but-empty";

    @Test
    void theSameTreeWithBThrowingInsteadOfCompletingIsInvalid(@TempDir Path root) {
        CoverageFixtures.writeJava(root, "src/app/Alpha.java");
        CoverageFixtures.writeJava(root, "src/app/Beta.java");

        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(PRODUCING, List.of("*.java"), "src"),
                        // The ONLY difference from the healthy twin: B throws instead of completing empty.
                        CoverageFixtures.throwing(FAILING, List.of("*.java")))
                .index(root);

        assertThat(manifest.artifactCount()).isPositive();
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        // The failed extractor produced nothing, so it must NOT also carry the FR-009 observation: that
        // WARN is for extractors that matched, produced nothing and did not fail.
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR);
    }
}
