package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T009) — the serve-time coverage truth table, over CONSTRUCTED census + manifest rows
 * with no filesystem.
 *
 * <p>Every cell asserts the exact diagnostic code and, where the contract pins one, the exact
 * {@code violationKind} token. "No exception was thrown" and "some diagnostic is present" are both
 * vacuous here: the whole feature is about which of four codes fires and whether the aggregate moves.
 */
class CoverageVerdictEvaluatorTest {

    private static final String GENERATION = "gen-345";

    // ---------------------------------------------------------------- fixtures

    private static CoverageCensus census(int numerator, int denominator, boolean honestZero,
            List<CoverageCensus.ExtractorRow> rows) {
        return new CoverageCensus(GENERATION, rows, numerator, denominator, honestZero, false, Map.of());
    }

    private static CoverageCensus censusWithSamples(int numerator, int denominator,
            List<CoverageCensus.ExtractorRow> rows, Map<String, List<String>> samples) {
        return new CoverageCensus(GENERATION, rows, numerator, denominator, false, false, samples);
    }

    private static CoverageCensus.ExtractorRow matched(String pluginId, int matchedFileCount,
            int artifactCount, PluginRunStatus runStatus) {
        return new CoverageCensus.ExtractorRow(pluginId, matchedFileCount, artifactCount, runStatus,
                matchedFileCount > 0 ? CoverageCensus.DOMAIN_MATCHED_NONZERO
                        : CoverageCensus.DOMAIN_MATCHED_ZERO);
    }

    private static CoverageCensus.ExtractorRow domainUnknown(String pluginId, int artifactCount,
            PluginRunStatus runStatus) {
        return new CoverageCensus.ExtractorRow(pluginId, null, artifactCount, runStatus,
                CoverageCensus.DOMAIN_UNKNOWN);
    }

    private static PluginStatus status(String pluginId, PluginRunStatus runStatus, int artifactCount,
            int linkCount) {
        return new PluginStatus(pluginId, "1.0.0", runStatus, artifactCount, linkCount, List.of());
    }

    private static IndexingManifest manifest(int artifactCount, List<PluginStatus> statuses,
            List<Diagnostic> diagnostics, Integer censusSchemaVersion, CoverageCensus census) {
        return new IndexingManifest(GENERATION, artifactCount, Map.of(), statuses, diagnostics, List.of(),
                "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(),
                statuses.stream().map(PluginStatus::pluginId).toList(), 0L, null, Map.of(), null, null, null,
                censusSchemaVersion, census);
    }

    private static IndexingManifest bound(int artifactCount, List<PluginStatus> statuses,
            CoverageCensus census) {
        return manifest(artifactCount, statuses, List.of(), CoverageCensus.CENSUS_SCHEMA_VERSION, census);
    }

    private static Diagnostic byCode(CoverageVerdictEvaluator.Verdict verdict, String code) {
        return verdict.diagnostics().stream().filter(d -> code.equals(d.code())).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractorRows(Diagnostic diagnostic) {
        return (List<Map<String, Object>>) diagnostic.details()
                .get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS);
    }

    // ---------------------------------------------------------------- R1

    @Test
    void wholeIndexZeroWithAMatchedDomainDemotesToInvalid() {
        // R1 / FR-015: artifactCount == 0 AND at least one walked file was matched. The measured
        // Liferay shape. Both conjuncts are required, and the two other cells below hold each of them
        // fixed while breaking the other.
        CoverageCensus census = census(0, 262, false,
                List.of(matched("alpha", 262, 0, PluginRunStatus.COMPLETED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(
                bound(0, List.of(status("alpha", PluginRunStatus.COMPLETED, 0, 0)), census));

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");
        Diagnostic violation = byCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(violation.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(violation.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND))
                .isEqualTo("whole_index_zero");
        assertThat(extractorRows(violation)).extracting(row -> row.get("pluginId"))
                .containsExactly("alpha");
        // FR-033: the census figure is in the MESSAGE at construction time, because the read surfaces
        // copy this diagnostic rather than rewriting it.
        assertThat(violation.message()).contains("0").contains("262");
        assertThat(violation.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR)).isEqualTo(0);
        assertThat(violation.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR)).isEqualTo(262);
        assertThat(violation.generationId()).isEqualTo(GENERATION);
    }

    @Test
    void wholeIndexZeroNamesEveryMatchedExtractorNotOnlyTheFirst() {
        // FR-015 is explicit that EVERY matched extractor is named. A first-match implementation passes
        // the cell above and fails here.
        CoverageCensus census = census(0, 12, false, List.of(
                matched("alpha", 7, 0, PluginRunStatus.COMPLETED),
                matched("beta", 5, 0, PluginRunStatus.COMPLETED),
                matched("gamma", 0, 0, PluginRunStatus.COMPLETED),
                domainUnknown("delta", 0, PluginRunStatus.COMPLETED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(bound(0, List.of(
                status("alpha", PluginRunStatus.COMPLETED, 0, 0),
                status("beta", PluginRunStatus.COMPLETED, 0, 0),
                status("gamma", PluginRunStatus.COMPLETED, 0, 0),
                status("delta", PluginRunStatus.COMPLETED, 0, 0)), census));

        Diagnostic violation = byCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION);
        // gamma matched ZERO files (FR-012) and delta's domain is undeterminable (FR-013); neither is a
        // violator, so naming them would be an accusation the census does not support.
        assertThat(extractorRows(violation)).extracting(row -> row.get("pluginId"))
                .containsExactly("alpha", "beta");
    }

    @Test
    void aBoundedPathSampleRidesEachNamedExtractor() {
        // R9 / RC-002: project-root-relative paths, at most 25, persisted with the generation.
        List<String> paths = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) {
            paths.add("app/domain/File" + i + ".java");
        }
        CoverageCensus census = censusWithSamples(0, 262,
                List.of(matched("alpha", 262, 0, PluginRunStatus.COMPLETED)),
                Map.of("alpha", List.copyOf(paths)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(
                bound(0, List.of(status("alpha", PluginRunStatus.COMPLETED, 0, 0)), census));

        Diagnostic violation = byCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION);
        @SuppressWarnings("unchecked")
        List<String> samples = (List<String>) extractorRows(violation).get(0).get("samplePaths");
        assertThat(samples).hasSize(25).contains("app/domain/File0.java");
        // No invented line locations: the subject is a file inventory, not a source construct.
        assertThat(samples).allSatisfy(path -> assertThat(path).doesNotContain(":L"));
        assertThat(violation.sourceLocation()).isNull();
    }

    // ---------------------------------------------------------------- R2

    @Test
    void aRecordedArtifactExtractorFailureDemotesEvenWhenOtherExtractorsProduced() {
        // R2 / FR-014, built as an ARTIFACT-extractor throw: runStatus FAILED is only reachable with
        // artifactCount == 0 AND linkCount == 0 (IndexingCoordinator.java:3099-3101). A link-extractor
        // throw reinstates cached links first, so it usually yields PARTIAL and would prove nothing.
        CoverageCensus census = census(9, 12, false, List.of(
                matched("alpha", 9, 40, PluginRunStatus.COMPLETED),
                matched("beta", 3, 0, PluginRunStatus.FAILED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(bound(40, List.of(
                status("alpha", PluginRunStatus.COMPLETED, 40, 12),
                status("beta", PluginRunStatus.FAILED, 0, 0)), census));

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");
        Diagnostic violation = byCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(violation.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND))
                .isEqualTo("recorded_failure");
        // The FR-014 membership is EXACTLY the failed-and-matched extractors. Naming alpha here would
        // turn a report about one throwing extractor into an accusation against a healthy one.
        assertThat(extractorRows(violation)).extracting(row -> row.get("pluginId")).containsExactly("beta");
    }

    @Test
    void aFailedExtractorThatMatchedNothingIsNotAViolation() {
        // FR-012 guards the second conjunct: FAILED alone is not enough.
        CoverageCensus census = census(9, 9, false, List.of(
                matched("alpha", 9, 40, PluginRunStatus.COMPLETED),
                matched("beta", 0, 0, PluginRunStatus.FAILED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(bound(40, List.of(
                status("alpha", PluginRunStatus.COMPLETED, 40, 12),
                status("beta", PluginRunStatus.FAILED, 0, 0)), census));

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
    }

    @Test
    void theUnionCaseCarriesItsOwnThirdToken() {
        // R11: FR-014 and FR-015 are independent predicates and all three combinations are reachable.
        CoverageCensus census = census(0, 12, false, List.of(
                matched("alpha", 7, 0, PluginRunStatus.FAILED),
                matched("beta", 5, 0, PluginRunStatus.COMPLETED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(bound(0, List.of(
                status("alpha", PluginRunStatus.FAILED, 0, 0),
                status("beta", PluginRunStatus.COMPLETED, 0, 0)), census));

        Diagnostic violation = byCode(verdict, IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(violation.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND))
                .isEqualTo("recorded_failure_and_whole_index_zero");
        // The union membership is FR-015's (superset) set; FR-014's subset stays recoverable as
        // runStatus == FAILED on the rows.
        assertThat(extractorRows(violation)).extracting(row -> row.get("pluginId"))
                .containsExactly("alpha", "beta");
        assertThat(extractorRows(violation)).filteredOn(row -> "FAILED".equals(row.get("runStatus")))
                .extracting(row -> row.get("pluginId")).containsExactly("alpha");
    }

    @Test
    void exactlyOneViolationDiagnosticIsEmittedPerGeneration() {
        // FR-033 / T026: one diagnostic carrying rows, never one per extractor — otherwise
        // Diagnostic.duplicateCodes reports a self-inflicted duplicate and the MCP DIAGNOSTICS_CAP is
        // consumed by a single violation on a many-extractor tree.
        CoverageCensus census = census(0, 30, false, List.of(
                matched("alpha", 10, 0, PluginRunStatus.COMPLETED),
                matched("beta", 10, 0, PluginRunStatus.COMPLETED),
                matched("gamma", 10, 0, PluginRunStatus.FAILED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(bound(0, List.of(
                status("alpha", PluginRunStatus.COMPLETED, 0, 0),
                status("beta", PluginRunStatus.COMPLETED, 0, 0),
                status("gamma", PluginRunStatus.FAILED, 0, 0)), census));

        assertThat(verdict.diagnostics())
                .filteredOn(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .hasSize(1);
    }

    // ---------------------------------------------------------------- R3

    @Test
    void aMatchedButEmptyExtractorOnAHealthyRunIsAWarnObservationOnly() {
        // R3 / FR-009 / SC-015: this is the COMMON case, not an exotic one — the spec's measured
        // inventory names six of sixteen domain-declaring default extractors hitting it on a healthy
        // tree. Demoting here would call nearly every corpus INVALID.
        CoverageCensus census = census(9, 12, false, List.of(
                matched("alpha", 9, 40, PluginRunStatus.COMPLETED),
                matched("beta", 3, 0, PluginRunStatus.COMPLETED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(bound(40, List.of(
                status("alpha", PluginRunStatus.COMPLETED, 40, 12),
                status("beta", PluginRunStatus.COMPLETED, 0, 0)), census));

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        Diagnostic warn = byCode(verdict, IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR);
        assertThat(warn.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(warn.details().get("pluginId")).isEqualTo("beta");
        assertThat(warn.details().get("matchedFileCount")).isEqualTo(3);
        assertThat(warn.details().get("runStatus")).isEqualTo("COMPLETED");
        // alpha produced artifacts, so it earns no observation at all.
        assertThat(verdict.diagnostics())
                .filteredOn(d -> IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR.equals(d.code()))
                .hasSize(1);
    }

    // ---------------------------------------------------------------- FR-016

    @Test
    void anHonestZeroIsAnInfoCodeAndABooleanAndNeverADemotion() {
        // FR-016 / SC-003. "No ERROR diagnostic" is vacuous here — MCP drops INFO unconditionally, so
        // the boolean is the only observable on that wire and BOTH must be asserted.
        CoverageCensus census = census(0, 0, true, List.of(
                domainUnknown("alpha", 0, PluginRunStatus.COMPLETED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(
                bound(0, List.of(status("alpha", PluginRunStatus.COMPLETED, 0, 0)), census));

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        Diagnostic info = byCode(verdict, IndexDiagnosticCodes.HONEST_ZERO);
        assertThat(info.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(verdict.censusSummary().honestZero()).isTrue();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
        assertThat(verdict.completeness().numerator()).isZero();
        assertThat(verdict.completeness().denominator()).isZero();
    }

    // ---------------------------------------------------------------- R6 / FR-037

    @Test
    void markerPresentWithNoCensusDemotesOnItsOwnDistinctCode() {
        // R6 / FR-037 / SC-016. Distinct from index.coverage_violation: this says the evidence base is
        // missing, not that coverage was measured and found empty.
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest(
                0, List.of(status("alpha", PluginRunStatus.COMPLETED, 0, 0)), List.of(),
                CoverageCensus.CENSUS_SCHEMA_VERSION, null));

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(IndexDiagnosticCodes.CENSUS_MISSING);
        assertThat(byCode(verdict, IndexDiagnosticCodes.CENSUS_MISSING).severity())
                .isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
        assertThat(verdict.censusSummary()).isNull();
    }

    @Test
    void aCensusBoundToAnotherGenerationIsStructurallyInvalid() {
        // R6's narrowed trigger: "structurally invalid" means the census generationId does not equal
        // the manifest's, or a required scalar is absent — never a torn JSON parse, which throws from
        // IndexingManifestStore long before any census rule runs.
        CoverageCensus foreign = new CoverageCensus("gen-OTHER",
                List.of(matched("alpha", 3, 0, PluginRunStatus.COMPLETED)), 0, 3, false, false, Map.of());
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest(
                0, List.of(status("alpha", PluginRunStatus.COMPLETED, 0, 0)), List.of(),
                CoverageCensus.CENSUS_SCHEMA_VERSION, foreign));

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(IndexDiagnosticCodes.CENSUS_MISSING);
    }

    // ---------------------------------------------------------------- FR-021

    @Test
    void aMarkerAbsentGenerationIsLegacyAndIsNeverDemoted() {
        // FR-021 / SC-006. This is also what makes the 118 pre-feature test-side manifests legal: if
        // the marker defaulted to PRESENT with a null census they would all deserialize INVALID.
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest(
                0, List.of(status("alpha", PluginRunStatus.COMPLETED, 0, 0)), List.of(), null, null));

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(verdict.diagnostics()).isEmpty();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
        assertThat(verdict.censusSummary()).isNull();
    }

    // ---------------------------------------------------------------- D14

    @Test
    void aConcurrentCallStubIsNotEvaluatedAtAll() {
        // D14 / FR-018: the stub manifest is zero artifacts with an empty roster and NO partial work.
        // Without this screen FR-016 would mis-diagnose an in-progress run as an honest zero.
        Diagnostic concurrent = new Diagnostic("index.concurrent_call", DiagnosticSeverity.ERROR,
                "An indexing run is already in progress.", List.of(), null, List.of(), "Wait.",
                GENERATION, "indexing-coordinator");
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest(
                0, List.of(), List.of(concurrent), CoverageCensus.CENSUS_SCHEMA_VERSION, null));

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(verdict.diagnostics()).isEmpty();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
    }

    @Test
    void anInFlightJobProducesNoVerdictAndAnUnknownCompleteness() {
        // FR-018 / FR-023 / SC-010: never a numeric value, never 0%, while ACCEPTED or RUNNING.
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.inFlight();

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(verdict.diagnostics()).isEmpty();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
        assertThat(verdict.censusSummary()).isNull();
    }

    // ---------------------------------------------------------------- FR-035 total order

    @Test
    void theTotalOrderPlacesInvalidBelowFailedAndAbovePartial() {
        // FR-035: NOT_INDEXED > INCOMPATIBLE > FAILED > INVALID > PARTIAL > STALE > FRESH.
        assertThat(CoverageVerdictEvaluator.moreSevere("FRESH", "INVALID")).isEqualTo("INVALID");
        assertThat(CoverageVerdictEvaluator.moreSevere("STALE", "INVALID")).isEqualTo("INVALID");
        assertThat(CoverageVerdictEvaluator.moreSevere("PARTIAL", "INVALID")).isEqualTo("INVALID");
        assertThat(CoverageVerdictEvaluator.moreSevere("FAILED", "INVALID")).isEqualTo("FAILED");
        assertThat(CoverageVerdictEvaluator.moreSevere("INCOMPATIBLE", "INVALID")).isEqualTo("INCOMPATIBLE");
        assertThat(CoverageVerdictEvaluator.moreSevere("NOT_INDEXED", "INVALID")).isEqualTo("NOT_INDEXED");
    }

    @Test
    void anUnrecognisedAggregateTokenIsNeverSilentlyOverwritten() {
        // Fail closed: an aggregate this feature has no opinion about (a token added later, or the
        // MCP-only "INDEXING") must not be replaced by INVALID on a guess.
        assertThat(CoverageVerdictEvaluator.moreSevere("INDEXING", "INVALID")).isEqualTo("INDEXING");
        assertThat(CoverageVerdictEvaluator.moreSevere(null, "INVALID")).isEqualTo("INVALID");
    }

    @Test
    void aLosingDemoterKeepsItsAggregateAndTheVerdictStillCarriesItsDiagnostic() {
        // SC-014: losing the aggregate field must never drop a diagnostic. FAILED outranks INVALID, and
        // the coverage ERROR is still published so the reader learns both facts.
        CoverageCensus census = census(0, 262, false,
                List.of(matched("alpha", 262, 0, PluginRunStatus.COMPLETED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(
                bound(0, List.of(status("alpha", PluginRunStatus.COMPLETED, 0, 0)), census));

        assertThat(CoverageVerdictEvaluator.aggregate("FAILED", verdict)).isEqualTo("FAILED");
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    // ---------------------------------------------------------------- determinism (FR-017, SC-007)

    @Test
    void repeatedEvaluationOfOneManifestIsByteIdentical() {
        // FR-017 / SC-007: same persisted generation ⇒ identical field values AND identical element
        // order, with no filesystem access.
        CoverageCensus census = census(0, 12, false, List.of(
                matched("beta", 5, 0, PluginRunStatus.COMPLETED),
                matched("alpha", 7, 0, PluginRunStatus.COMPLETED)));
        IndexingManifest manifest = bound(0, List.of(
                status("beta", PluginRunStatus.COMPLETED, 0, 0),
                status("alpha", PluginRunStatus.COMPLETED, 0, 0)), census);

        CoverageVerdictEvaluator.Verdict first = CoverageVerdictEvaluator.evaluate(manifest);
        CoverageVerdictEvaluator.Verdict second = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(second).isEqualTo(first);
        assertThat(extractorRows(byCode(second, IndexDiagnosticCodes.COVERAGE_VIOLATION)))
                .isEqualTo(extractorRows(byCode(first, IndexDiagnosticCodes.COVERAGE_VIOLATION)));
    }

    @Test
    void completenessIsReadStraightOffThePersistedCensus() {
        // FR-019: the value is never derived from freshness, and a low-but-non-zero ratio never demotes
        // (FR-030) — the US3 headline case is a FRESH, 4%-complete index.
        CoverageCensus census = census(12, 262, false,
                List.of(matched("alpha", 262, 40, PluginRunStatus.COMPLETED)));
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(
                bound(40, List.of(status("alpha", PluginRunStatus.COMPLETED, 40, 3)), census));

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(verdict.completeness()).isEqualTo(Completeness.of(12, 262, false));
        assertThat(verdict.completeness().value()).isEqualTo("0.0458");
        assertThat(verdict.censusSummary().completenessNumerator()).isEqualTo(12);
        assertThat(verdict.censusSummary().completenessDenominator()).isEqualTo(262);
    }
}
