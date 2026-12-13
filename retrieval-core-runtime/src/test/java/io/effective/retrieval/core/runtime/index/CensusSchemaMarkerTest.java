package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T047, TQ-011 / FR-021 / FR-037 / SC-016) — the census-schema MARKER, not the census, is
 * what separates "written before this feature" from "its evidence base went missing".
 *
 * <p>Both shapes deserialize into a structurally valid manifest and both have a null census, so nothing
 * about the census component itself can tell them apart. Getting this backwards is not a small error in
 * either direction: treat marker-absent as FR-037 and every pre-feature generation in the world is
 * demoted at once; treat marker-present-census-absent as FR-021 and a generation whose evidence was
 * lost reports a readable, undemoted {@code UNKNOWN}.
 */
class CensusSchemaMarkerTest {

    private static IndexingManifest manifest(Integer marker, CoverageCensus census) {
        return new IndexingManifest("gen-1", 0, Map.of(), List.of(), List.of(), List.of(),
                Instant.EPOCH.toString(), Map.of(), Map.of(), 0, Map.of(), List.of(), 0L, 0,
                Map.of(), "1", "10.0", "test", marker, census);
    }

    private static CoverageCensus census(String generationId) {
        return new CoverageCensus(generationId, List.of(), 0, 0, false, false, Map.of());
    }

    @Test
    void markerPresentWithNoCensusIsInvalidWithItsOwnDistinctCode() {
        CoverageVerdictEvaluator.Verdict verdict =
                CoverageVerdictEvaluator.evaluate(manifest(CoverageCensus.CENSUS_SCHEMA_VERSION, null));

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");
        assertThat(verdict.completeness().value()).isEqualTo(Completeness.UNKNOWN);
        assertThat(verdict.censusSummary()).isNull();
        // Distinct from index.coverage_violation, and asserted as an exact set: the two codes carry
        // different remediations and different negative-claim semantics, and a build that reused the
        // violation code here would satisfy every "is INVALID" assertion in this feature.
        assertThat(codes(verdict.diagnostics())).containsExactly(IndexDiagnosticCodes.CENSUS_MISSING);
    }

    @Test
    void markerPresentWithACensusBoundToAnotherGenerationIsAlsoStructurallyInvalid() {
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator
                .evaluate(manifest(CoverageCensus.CENSUS_SCHEMA_VERSION, census("some-other-generation")));

        // A census that describes a different run is evidence about something else. Accepting it would
        // publish another generation's completeness ratio under this generation's id.
        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(codes(verdict.diagnostics())).containsExactly(IndexDiagnosticCodes.CENSUS_MISSING);
    }

    @Test
    void markerAbsentIsTheLegacyPathAndIsNotDemoted() {
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest(null, null));

        // FR-021 / SC-016. This is also the convenience-overload default, so it is what keeps every
        // pre-feature fixture in this repository legal.
        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(verdict.completeness().value()).isEqualTo(Completeness.UNKNOWN);
        assertThat(verdict.diagnostics()).isEmpty();
    }

    @Test
    void markerPresentWithAMatchingCensusIsEvaluatedNormally() {
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator
                .evaluate(manifest(CoverageCensus.CENSUS_SCHEMA_VERSION, census("gen-1")));

        // The one-variable control: same manifest, same marker, census present and correctly bound.
        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(verdict.censusSummary()).isNotNull();
    }

    @Test
    void bothShapesSurviveARoundTripThroughTheManifestStore(@TempDir Path root) {
        IndexingManifestStore store = new IndexingManifestStore();
        Path markerOnly = root.resolve("marker-only.json");
        Path legacy = root.resolve("legacy.json");

        store.save(markerOnly, manifest(CoverageCensus.CENSUS_SCHEMA_VERSION, null));
        store.save(legacy, manifest(null, null));

        // The distinction has to survive JSON, because that is the only form the evaluator ever sees in
        // production. A mapper that defaulted the absent marker to the current version would erase it.
        assertThat(store.load(markerOnly).orElseThrow().censusSchemaVersion())
                .isEqualTo(CoverageCensus.CENSUS_SCHEMA_VERSION);
        assertThat(store.load(legacy).orElseThrow().censusSchemaVersion()).isNull();
        assertThat(CoverageVerdictEvaluator.evaluate(store.load(markerOnly).orElseThrow())
                .demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.evaluate(store.load(legacy).orElseThrow())
                .demotesToInvalid()).isFalse();
    }

    @Test
    void tornJsonThrowsFromTheStoreAndNeverReachesTheCensusRules(@TempDir Path root) throws IOException {
        Path torn = root.resolve("torn.json");
        Files.writeString(torn, "{\"generationId\": \"gen-1\", \"artifactCo");

        // plan R6: a torn manifest is NOT the FR-037 shape. It throws before any census rule runs, so a
        // fixture written to "prove" FR-037 with torn JSON would be exercising the store, not the rule.
        assertThatThrownBy(() -> new IndexingManifestStore().load(torn))
                .isInstanceOf(IndexingException.class);
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
