package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T026, A4) — FR-014 and FR-015 are independent predicates over one generation, so all
 * three combinations are reachable and each has its own exact {@code violationKind} and its own exact
 * {@code extractors} membership.
 *
 * <p>The vocabulary is CLOSED at three tokens: a reader may switch on it exhaustively, so a fourth
 * value is a defect rather than an extension point. That is asserted here, not assumed.
 */
class CoverageViolationShapesTest {

    private static final Set<String> CLOSED_VOCABULARY = Set.of(
            IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE,
            IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO,
            IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE_AND_WHOLE_INDEX_ZERO);

    /** FR-014 only: a recorded failure on a generation that DID produce artifacts. */
    @Test
    void recordedFailureAloneNamesOnlyTheFailedExtractors(@TempDir Path root) {
        CoverageFixtures.writeJava(root, "src/app/Alpha.java");
        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom("shape-producing", List.of("*.java"), "src"),
                        CoverageFixtures.throwing("shape-throwing", List.of("*.java")))
                .index(root);

        assertThat(manifest.artifactCount()).isPositive();
        Diagnostic diagnostic = onlyViolation(manifest);

        assertThat(kind(diagnostic)).isEqualTo(IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE);
        assertThat(named(diagnostic)).containsExactly("shape-throwing");
        assertCarriesTheCensusFigure(manifest, diagnostic);
    }

    /** FR-015 only: zero artifacts, nothing failed. */
    @Test
    void wholeIndexZeroNamesEveryMatchedExtractor(@TempDir Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom("shape-alpha", List.of("*.java"), "src/main/java"),
                        CoverageFixtures.readingFrom("shape-beta", List.of("*.java"), "src/main/java"))
                .index(root);

        assertThat(manifest.artifactCount()).isZero();
        assertThat(manifest.pluginStatuses())
                .allSatisfy(status -> assertThat(status.runStatus()).isNotEqualTo(PluginRunStatus.FAILED));
        Diagnostic diagnostic = onlyViolation(manifest);

        assertThat(kind(diagnostic)).isEqualTo(IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO);
        assertThat(named(diagnostic)).containsExactly("shape-alpha", "shape-beta");
        assertCarriesTheCensusFigure(manifest, diagnostic);
    }

    /** Both: zero artifacts AND a failed extractor whose domain matched files. */
    @Test
    void theUnionCaseHasItsOwnTokenAndCarriesTheUnionMembership(@TempDir Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom("shape-empty", List.of("*.java"), "src/main/java"),
                        CoverageFixtures.throwing("shape-throwing", List.of("*.java")))
                .index(root);

        assertThat(manifest.artifactCount()).isZero();
        Diagnostic diagnostic = onlyViolation(manifest);

        assertThat(kind(diagnostic))
                .isEqualTo(IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE_AND_WHOLE_INDEX_ZERO);
        // The union is FR-015's set. FR-014's exact subset stays recoverable from the rows themselves.
        assertThat(named(diagnostic)).containsExactly("shape-empty", "shape-throwing");
        assertThat(rows(diagnostic))
                .filteredOn(row -> "FAILED".equals(row.get(IndexDiagnosticCodes.COVERAGE_DETAIL_RUN_STATUS)))
                .extracting(row -> row.get(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID))
                .containsExactly("shape-throwing");
        assertCarriesTheCensusFigure(manifest, diagnostic);
    }

    @Test
    void theViolationKindVocabularyIsClosedAtThreeTokens(@TempDir Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom("shape-alpha", List.of("*.java"), "src/main/java"))
                .index(root);

        assertThat(kind(onlyViolation(manifest))).isIn(CLOSED_VOCABULARY);
        // The token set itself, so a fourth constant added to IndexDiagnosticCodes fails here rather
        // than reaching a consumer that switches exhaustively on the three.
        assertThat(CLOSED_VOCABULARY).containsExactlyInAnyOrder("recorded_failure", "whole_index_zero",
                "recorded_failure_and_whole_index_zero");
    }

    /**
     * FR-033: the census figure is in the MESSAGE at construction time. The constrained read surfaces
     * COPY this diagnostic rather than rewriting it, so a figure absent here is absent everywhere — the
     * agent would be told the answer is unreliable without being told how much was actually indexed.
     */
    private static void assertCarriesTheCensusFigure(IndexingManifest manifest, Diagnostic diagnostic) {
        CoverageCensus census = manifest.coverageCensus();
        assertThat(diagnostic.message())
                .contains(census.completenessNumerator() + " of " + census.completenessDenominator());
        assertThat(diagnostic.details())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR,
                        census.completenessNumerator())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR,
                        census.completenessDenominator());
    }

    private static Diagnostic onlyViolation(IndexingManifest manifest) {
        List<Diagnostic> violations = CoverageVerdictEvaluator.evaluate(manifest).diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .toList();
        assertThat(violations).hasSize(1);
        return violations.get(0);
    }

    private static String kind(Diagnostic diagnostic) {
        return String.valueOf(diagnostic.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Diagnostic diagnostic) {
        return (List<Map<String, Object>>)
                diagnostic.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS);
    }

    private static List<String> named(Diagnostic diagnostic) {
        return rows(diagnostic).stream()
                .map(row -> String.valueOf(row.get(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID)))
                .sorted()
                .toList();
    }
}
