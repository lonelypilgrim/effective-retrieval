package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T029, TQ-009 / FR-035 / FR-039) — the coverage verdict against every other cause that
 * can move the aggregate.
 *
 * <p>Per cell: the exact aggregate, the exact set of diagnostic codes, and whether a losing demoter
 * keeps its diagnostic. The total order is
 * {@code NOT_INDEXED > INCOMPATIBLE > FAILED > INVALID > PARTIAL > STALE > FRESH}, and "losing" means
 * losing the FIELD, never losing the REASON: a status that reports {@code FAILED} while a coverage
 * violation also holds still carries {@code index.coverage_violation}, because the two are
 * distinguished by code and neither may mask the other.
 */
class CoveragePrecedenceMatrixTest {

    @Test
    void violationOverFresh(@TempDir Path project) {
        RetrievalStatus status = invalidService(project).status();

        assertThat(status.freshness()).isEqualTo("INVALID");
        assertThat(codes(status)).containsExactly(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void violationOverStaleKeepsBothReasons(@TempDir Path project) {
        RetrievalService service = invalidService(project);
        // Make the manifest generation disagree with Lucene's: status() reports STALE and emits
        // retrieval.stale_generation. INVALID is more severe, so it takes the field — and the staleness
        // is still true, so its diagnostic stays.
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(project),
                CoverageServiceFixture.manifest("generation-MISMATCH",
                        CoverageCensus.CENSUS_SCHEMA_VERSION, mismatchedCensus(),
                        CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes()));

        RetrievalStatus status = service.status();

        assertThat(status.freshness()).isEqualTo("INVALID");
        assertThat(codes(status)).containsExactlyInAnyOrder("retrieval.stale_generation",
                IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void violationOverThe337PartialVerdictKeepsBothReasons(@TempDir Path project) {
        // The 337 verdict makes the aggregate PARTIAL. INVALID outranks PARTIAL, so the field is
        // INVALID; both codes remain, distinguished by code rather than by freshness.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                CoverageServiceFixture.implausibleKinds(), CoverageServiceFixture.implausibleLinkTypes());

        RetrievalStatus status = service.status();

        assertThat(status.freshness()).isEqualTo("INVALID");
        assertThat(codes(status)).containsExactlyInAnyOrder(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM,
                IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void violationOverDriftPartialIsMandatory(@TempDir Path project) {
        // FR-039. The drift branch returns EARLY, from its own return statement, so a verdict applied
        // only on the routine-poll path would silently skip every drifted generation — and drift is
        // exactly when a reader most needs to know the generation is also incomplete.
        RetrievalService service = invalidService(project);
        service.recordDriftForTest("snapshot-gen-other");

        RetrievalStatus status = service.status();

        assertThat(status.freshness()).isEqualTo("INVALID");
        assertThat(codes(status)).containsExactlyInAnyOrder(ChainDiagnosticCodes.GENERATION_DRIFT,
                IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void aHealthyCensusLeavesTheAggregateAndTheDiagnosticSetUntouched(@TempDir Path project) {
        RetrievalStatus status = CoverageServiceFixture.serviceWith(project,
                        CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.healthyCensus(),
                        CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes())
                .status();

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(codes(status)).isEmpty();
    }

    @Test
    void theConcurrentCallStubIsNotJudgedAtAll(@TempDir Path project) {
        // D14 / FR-018: the concurrent-call stub is not a generation, it is a refusal to start one.
        // Judging it would judge a run still being written, and FR-016 would mis-read it as an honest
        // zero. FAILED also outranks INVALID, so even a verdict could not take the field here.
        IndexingManifest stub = new IndexingManifest("gen-concurrent", 0, Map.of(), List.of(),
                List.of(new Diagnostic("index.concurrent_call", DiagnosticSeverity.WARN,
                        "An index run is already in progress.", List.of(), null, List.of(),
                        "Wait for the running index to finish.", "gen-concurrent", "core-runtime")),
                "2026-08-16T00:00:00Z");

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(stub);

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(verdict.diagnostics()).isEmpty();
        assertThat(verdict.completeness().value()).isEqualTo(Completeness.UNKNOWN);
        assertThat(CoverageVerdictEvaluator.aggregate("FAILED", verdict)).isEqualTo("FAILED");
        assertThat(CoverageVerdictEvaluator.moreSevere("FAILED", "INVALID")).isEqualTo("FAILED");
    }

    @Test
    void anInFlightJobHasNoVerdictAndUnknownCompleteness() {
        // FR-018 / FR-023: a partially written generation has not failed to cover anything yet, and
        // 0% would be a numeric claim about a run that has not finished.
        CoverageVerdictEvaluator.Verdict inFlight = CoverageVerdictEvaluator.inFlight();

        assertThat(inFlight.demotesToInvalid()).isFalse();
        assertThat(inFlight.diagnostics()).isEmpty();
        assertThat(inFlight.completeness().value()).isEqualTo(Completeness.UNKNOWN);
        assertThat(inFlight.censusSummary()).isNull();
    }

    @Test
    void aLosingDemoterStillKeepsItsDiagnostic() {
        // SC-014, isolated from any surface: the aggregate join and the diagnostic overlay are two
        // separate decisions, and losing the field must never delete the reason.
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(
                CoverageServiceFixture.manifest(CoverageServiceFixture.GENERATION,
                        CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                        CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes()));

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("NOT_INDEXED", verdict)).isEqualTo("NOT_INDEXED");
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    private static RetrievalService invalidService(Path project) {
        return CoverageServiceFixture.serviceWith(project, CoverageCensus.CENSUS_SCHEMA_VERSION,
                CoverageServiceFixture.demotingCensus(), CoverageServiceFixture.healthyKinds(),
                CoverageServiceFixture.healthyLinkTypes());
    }

    /** The demoting census rebound to the mismatched generation id, so FR-037 does not fire instead. */
    private static CoverageCensus mismatchedCensus() {
        CoverageCensus census = CoverageServiceFixture.demotingCensus();
        return new CoverageCensus("generation-MISMATCH", census.extensionCounts(), census.extractorRows(),
                census.domainUnknownExtractors(), census.excludedByRuleCount(),
                census.unclaimedByAnyExtractorCount(), census.artifactPathsOutsideWalkCount(),
                census.completenessNumerator(), census.completenessDenominator(), census.basisLabel(),
                census.honestZero(), census.partialWalk(), census.extensionTruncation(),
                census.extractorTruncation(), census.pathSamplesByExtractor());
    }

    private static List<String> codes(RetrievalStatus status) {
        return status.diagnostics().stream().map(Diagnostic::code).toList();
    }
}
