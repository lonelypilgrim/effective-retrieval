package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T022, US1 Independent Test) — a generation that published NOTHING from files an active
 * extractor's declared type domain matched reports {@code INVALID}, names every such extractor, and
 * says so identically on a second read.
 *
 * <p>This is the measured Liferay shape: three {@code .java} files on disk, two extractors whose
 * declared {@code *.java} type domain matches all three, and a resolved read scope
 * ({@code src/main/java}) that holds none of them. Nothing failed; nothing was produced; before this
 * feature the run called itself {@code FRESH}.
 */
class WholeIndexZeroDemotionTest {

    private static final String ALPHA = "coverage-alpha";
    private static final String BETA = "coverage-beta";

    private static IndexingManifest indexWholeIndexZero(java.nio.file.Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java"),
                        CoverageFixtures.readingFrom(BETA, List.of("*.java"), "src/main/java"))
                .index(root);
    }

    private static Diagnostic violation(CoverageVerdictEvaluator.Verdict verdict) {
        List<Diagnostic> violations = verdict.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .toList();
        // Exactly one per generation, never one per extractor (FR-033 / T026).
        assertThat(violations).hasSize(1);
        return violations.get(0);
    }

    @Test
    void aRunThatProducedNothingFromMatchedFilesIsInvalidAndNamesEveryMatchedExtractor(
            @TempDir java.nio.file.Path root) {
        IndexingManifest manifest = indexWholeIndexZero(root);

        assertThat(manifest.artifactCount()).isZero();
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");

        Diagnostic diagnostic = violation(verdict);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(diagnostic.details())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND,
                        IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO)
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT, 0);
        // FR-015 names EVERY matched extractor. An implementation that reported only the first would
        // pass a "the diagnostic mentions an extractor" assertion and hide half the failure.
        assertThat(namedExtractors(diagnostic)).containsExactlyInAnyOrder(ALPHA, BETA);
    }

    @Test
    void theDiagnosticCarriesABoundedProjectRelativePathSampleAndNoInventedLineLocation(
            @TempDir java.nio.file.Path root) {
        IndexingManifest manifest = indexWholeIndexZero(root);

        Diagnostic diagnostic = violation(CoverageVerdictEvaluator.evaluate(manifest));

        // RC-002: the subject is a FILE INVENTORY, not a source construct, so there is no honest line
        // range to publish and none is invented.
        assertThat(diagnostic.sourceLocation()).isNull();
        for (Map<String, Object> row : extractorRows(diagnostic)) {
            @SuppressWarnings("unchecked")
            List<String> samplePaths =
                    (List<String>) row.get(IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS);
            assertThat(samplePaths).isNotEmpty().hasSizeLessThanOrEqualTo(CoverageCensus.PATH_SAMPLE_LIMIT);
            assertThat(samplePaths).allSatisfy(path -> {
                assertThat(path).doesNotStartWith("/").doesNotContain(root.toString());
                assertThat(root.resolve(path)).exists();
            });
            assertThat(samplePaths).contains("app/domain/AccountBook.java");
        }
    }

    @Test
    void theCensusIsPersistedSoASecondReadRepeatsTheVerdictWithoutReIndexing(
            @TempDir java.nio.file.Path root) {
        IndexingManifest fromRun = indexWholeIndexZero(root);

        IndexingManifest reloaded = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(root)).orElseThrow();

        assertThat(reloaded.censusSchemaVersion()).isEqualTo(CoverageCensus.CENSUS_SCHEMA_VERSION);
        assertThat(reloaded.coverageCensus()).isNotNull();
        assertThat(reloaded.coverageCensus().generationId()).isEqualTo(reloaded.generationId());

        Diagnostic first = violation(CoverageVerdictEvaluator.evaluate(fromRun));
        Diagnostic second = violation(CoverageVerdictEvaluator.evaluate(reloaded));

        // FR-017: identical code, identical kind, identical counts — nothing is re-walked at read time,
        // so two reads of one generation cannot disagree.
        assertThat(second.code()).isEqualTo(first.code());
        assertThat(second.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND))
                .isEqualTo(first.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND));
        assertThat(second.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR))
                .isEqualTo(first.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR));
        assertThat(second.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR))
                .isEqualTo(first.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR));
        assertThat(second.message()).isEqualTo(first.message());
        assertThat(namedExtractors(second)).isEqualTo(namedExtractors(first));
    }

    @Test
    void theCompletenessNumeratorIsZeroAndTheDenominatorIsTheMatchedFileCount(
            @TempDir java.nio.file.Path root) {
        IndexingManifest manifest = indexWholeIndexZero(root);

        CoverageCensus census = manifest.coverageCensus();

        // The three .java files under app/domain are matched by both extractors' *.java domain and
        // contributed nothing. The denominator is the UNION of matched files, so it is 3 and not 6.
        assertThat(census.completenessDenominator()).isEqualTo(3);
        assertThat(census.completenessNumerator()).isZero();
        assertThat(census.honestZero()).isFalse();
        assertThat(census.partialWalk()).isFalse();
        assertThat(CoverageVerdictEvaluator.evaluate(manifest).completeness().value()).isEqualTo("0.0000");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractorRows(Diagnostic diagnostic) {
        return (List<Map<String, Object>>)
                diagnostic.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS);
    }

    private static List<String> namedExtractors(Diagnostic diagnostic) {
        return extractorRows(diagnostic).stream()
                .map(row -> String.valueOf(row.get(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID)))
                .sorted()
                .toList();
    }
}
