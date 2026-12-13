package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T072, TQ-008 / SC-013) — the INPUT-LEVEL sabotage cells for the three coverage-honesty
 * predicates, built to the shape of {@code ImplausibilitySabotageTest} rather than merely "following"
 * it. That file's structure is three things, not one, and all three are reproduced per predicate:
 *
 * <ol>
 *   <li>the pathological input, asserted to FIRE;</li>
 *   <li>a <b>one-variable control</b>, asserted NOT to fire — byte-identical but for the single field
 *       the rule keys on. Without it a sabotage cell proves only that SOMETHING fires;</li>
 *   <li>the <b>absent-rule</b> cell, stating what would be missed if the rule were not registered at
 *       all — the cost of losing the guard, written down rather than assumed.</li>
 * </ol>
 *
 * <p><b>What this file does and does not discharge.</b> It falsifies the PREDICATES, and it is
 * reproducible in CI, which is why feature 337 chose this form. It does <b>not</b> discharge TQ-008's
 * and SC-013's literal wording, which are claims about the WIRING — "a build with the demotion branch
 * removed fails at least one test". A test cannot assert that about the build it is part of. That is
 * T072a: the two source-level sabotages, executed, with their transcripts recorded in
 * {@code specs/345-index-completeness-honesty/evidence.md}. Neither task substitutes for the other and
 * this comment exists so nobody later assumes it does.
 */
class CoverageHonestySabotageTest {

    private static final String GENERATION = "gen-sabotage";
    private static final String ALPHA = "coverage-alpha";

    // ================================================================ fixtures

    private static CoverageCensus.ExtractorRow row(String pluginId, int matchedFileCount,
            int artifactCount, PluginRunStatus runStatus) {
        return new CoverageCensus.ExtractorRow(pluginId, matchedFileCount, artifactCount, runStatus,
                matchedFileCount > 0 ? CoverageCensus.DOMAIN_MATCHED_NONZERO
                        : CoverageCensus.DOMAIN_MATCHED_ZERO);
    }

    private static IndexingManifest manifest(int artifactCount, List<CoverageCensus.ExtractorRow> rows,
            Integer censusSchemaVersion, CoverageCensus census) {
        List<PluginStatus> statuses = rows.stream()
                .map(r -> new PluginStatus(r.pluginId(), "1.0.0", r.runStatus(), r.artifactCount(), 0,
                        List.of()))
                .toList();
        return new IndexingManifest(GENERATION, artifactCount, Map.of(), statuses, List.of(), List.of(),
                "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(),
                statuses.stream().map(PluginStatus::pluginId).toList(), 0L, null, Map.of(), null, null,
                null, censusSchemaVersion, census);
    }

    private static boolean hasCode(CoverageVerdictEvaluator.Verdict verdict, String code) {
        return verdict.diagnostics().stream().map(Diagnostic::code).anyMatch(code::equals);
    }

    // ================================================================ FR-015: whole-index zero

    /**
     * The measured Liferay shape: 262 files matched by an active extractor's declared type domain, zero
     * artifacts published, nothing recorded as failed. Before this feature it called itself {@code FRESH}.
     */
    private static IndexingManifest wholeIndexZeroShape() {
        List<CoverageCensus.ExtractorRow> rows =
                List.of(row(ALPHA, 262, 0, PluginRunStatus.COMPLETED));
        return manifest(0, rows, CoverageCensus.CENSUS_SCHEMA_VERSION,
                new CoverageCensus(GENERATION, rows, 0, 262, false, false,
                        Map.of(ALPHA, List.of("src/Order.java"))));
    }

    /**
     * The ONE-VARIABLE control: the same generation with the matched count moved to zero and every other
     * field identical. That is FR-016's honest zero — a valid empty index, not a coverage failure.
     */
    private static IndexingManifest wholeIndexZeroControl() {
        List<CoverageCensus.ExtractorRow> rows = List.of(row(ALPHA, 0, 0, PluginRunStatus.COMPLETED));
        return manifest(0, rows, CoverageCensus.CENSUS_SCHEMA_VERSION,
                new CoverageCensus(GENERATION, rows, 0, 0, true, false,
                        Map.of(ALPHA, List.of("src/Order.java"))));
    }

    @Test
    void theWholeIndexZeroRuleFiresOnTheMeasuredShape() {
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(wholeIndexZeroShape());

        assertThat(verdict.demotesToInvalid())
                .as("the rule must fire on the exact shape it was built for, or it is decoration")
                .isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict))
                .isEqualTo(CoverageVerdictEvaluator.INVALID);
        Diagnostic violation = verdict.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(violation.details())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND,
                        IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO);
    }

    @Test
    void theSameGenerationWithNothingMatchedIsAnHonestZeroAndIsNotDemoted() {
        // The one variable is the matched count (262 → 0). Artifact count, plugin id, run status, sample
        // paths and generation id are all unchanged, so this isolates the conjunct the rule keys on.
        CoverageVerdictEvaluator.Verdict verdict =
                CoverageVerdictEvaluator.evaluate(wholeIndexZeroControl());

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(hasCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION)).isFalse();
        assertThat(hasCode(verdict, IndexDiagnosticCodes.HONEST_ZERO)).isTrue();
        assertThat(verdict.censusSummary().honestZero()).isTrue();
    }

    @Test
    void withNoCensusSchemaMarkerTheRuleCannotFireAtAllAndTheGenerationCallsItselfFresh() {
        // The absent-rule cell. The marker is what admits a generation to the coverage rules at all
        // (FR-021), so a build that stopped stamping it would leave EVERY generation — including this
        // measured wipe shape — reporting FRESH, with every other cell in this feature still green.
        IndexingManifest unmarked = manifest(0, List.of(row(ALPHA, 262, 0, PluginRunStatus.COMPLETED)),
                null, null);

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(unmarked);

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(verdict.diagnostics()).isEmpty();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
    }

    // ================================================================ FR-014: recorded failure

    /**
     * An ARTIFACT-extractor throw: {@code runStatus == FAILED} with zero artifacts and zero links
     * ({@code PluginStatusBuilder}'s FAILED ternary), while a second extractor produced plenty. The
     * generation is NOT whole-index zero — that is the point, because the two rules must be
     * independently falsifiable.
     */
    private static IndexingManifest recordedFailureShape() {
        List<CoverageCensus.ExtractorRow> rows = List.of(
                row("coverage-healthy", 40, 40, PluginRunStatus.COMPLETED),
                row(ALPHA, 12, 0, PluginRunStatus.FAILED));
        return manifest(40, rows, CoverageCensus.CENSUS_SCHEMA_VERSION,
                new CoverageCensus(GENERATION, rows, 40, 52, false, false, Map.of()));
    }

    /** The one-variable control: the identical generation with that extractor's run status COMPLETED. */
    private static IndexingManifest recordedFailureControl() {
        List<CoverageCensus.ExtractorRow> rows = List.of(
                row("coverage-healthy", 40, 40, PluginRunStatus.COMPLETED),
                row(ALPHA, 12, 0, PluginRunStatus.COMPLETED));
        return manifest(40, rows, CoverageCensus.CENSUS_SCHEMA_VERSION,
                new CoverageCensus(GENERATION, rows, 40, 52, false, false, Map.of()));
    }

    @Test
    void theRecordedFailureRuleFiresEvenThoughAnotherExtractorProducedPlenty() {
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(recordedFailureShape());

        assertThat(verdict.demotesToInvalid()).isTrue();
        Diagnostic violation = verdict.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(violation.details())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND,
                        IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE);
        // ...and it names the FAILED extractor only, not the healthy one that happened to be present.
        assertThat(namedExtractors(violation)).containsExactly(ALPHA);
    }

    @Test
    void theSameGenerationWithThatExtractorCompletedIsAWarnAndNotADemotion() {
        // The one variable is the run status (FAILED → COMPLETED). The extractor still matched 12 files
        // and still produced nothing, so this is FR-009's observation — a WARN, never a demotion.
        CoverageVerdictEvaluator.Verdict verdict =
                CoverageVerdictEvaluator.evaluate(recordedFailureControl());

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(hasCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION)).isFalse();
        assertThat(hasCode(verdict, IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR)).isTrue();
    }

    @Test
    void withoutTheRecordedFailureRuleAPartiallyIndexedProjectWouldReportFresh() {
        // The absent-rule cell for FR-014, expressed as the state the rule exists to refuse: a
        // generation carrying 40 artifacts from one extractor while another one FAILED outright is not
        // an honest FRESH, and nothing else in the pipeline demotes it (artifactCount > 0, so FR-015
        // cannot fire, and the WARN is non-demoting by construction).
        CoverageVerdictEvaluator.Verdict withoutFailure =
                CoverageVerdictEvaluator.evaluate(recordedFailureControl());

        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", withoutFailure)).isEqualTo("FRESH");
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH",
                CoverageVerdictEvaluator.evaluate(recordedFailureShape())))
                .isEqualTo(CoverageVerdictEvaluator.INVALID);
    }

    // ================================================================ FR-037: the census projection

    /** The marker is stamped and the census component is gone — the evidence base went missing. */
    private static IndexingManifest censusMissingShape() {
        return manifest(40, List.of(row(ALPHA, 40, 40, PluginRunStatus.COMPLETED)),
                CoverageCensus.CENSUS_SCHEMA_VERSION, null);
    }

    /** The one-variable control: the identical manifest with its census present. */
    private static IndexingManifest censusPresentControl() {
        List<CoverageCensus.ExtractorRow> rows = List.of(row(ALPHA, 40, 40, PluginRunStatus.COMPLETED));
        return manifest(40, rows, CoverageCensus.CENSUS_SCHEMA_VERSION,
                new CoverageCensus(GENERATION, rows, 40, 40, false, false, Map.of()));
    }

    @Test
    void aMarkedGenerationWithNoCensusIsInvalidAndSaysWhy() {
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(censusMissingShape());

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(hasCode(verdict, IndexDiagnosticCodes.CENSUS_MISSING)).isTrue();
        // ...and it does NOT masquerade as a coverage violation: the two have different remedies.
        assertThat(hasCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION)).isFalse();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
    }

    @Test
    void theSameManifestWithItsCensusPresentIsNotDemoted() {
        // The one variable is the census component itself. Same generation id, same counts, same roster.
        CoverageVerdictEvaluator.Verdict verdict =
                CoverageVerdictEvaluator.evaluate(censusPresentControl());

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(hasCode(verdict, IndexDiagnosticCodes.CENSUS_MISSING)).isFalse();
        assertThat(verdict.completeness().value()).isEqualTo("1.0000");
    }

    @Test
    void aCensusBoundToAnotherGenerationIsTreatedAsMissingRatherThanTrusted() {
        // The absent-rule cell for FR-037, and the subtler half of it: a census that IS present but
        // belongs to a different generation would, without the generation-id check, be published as this
        // generation's completeness — a number that is precise, plausible, and about another index.
        List<CoverageCensus.ExtractorRow> rows = List.of(row(ALPHA, 40, 40, PluginRunStatus.COMPLETED));
        IndexingManifest crossBound = manifest(40, rows, CoverageCensus.CENSUS_SCHEMA_VERSION,
                new CoverageCensus("gen-SOMEONE-ELSE", rows, 40, 40, false, false, Map.of()));

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(crossBound);

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(hasCode(verdict, IndexDiagnosticCodes.CENSUS_MISSING)).isTrue();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
    }

    @SuppressWarnings("unchecked")
    private static List<String> namedExtractors(Diagnostic violation) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) violation.details()
                .get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS);
        return rows.stream()
                .map(r -> (String) r.get(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID)).toList();
    }
}
