package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (final review round 2, I2) — FR-033's {@code impact} arm, END TO END on a real generation.
 *
 * <h2>Why this file exists</h2>
 *
 * <p>FR-033 registers {@code index.coverage_violation} with feature 337's negative-claim suppression so
 * a violating generation cannot serve {@code "X has no recorded dependents"} as a fact. Round 2 of the
 * final review reported that no run had ever been shown to exercise that arm, and it was right about
 * the two shapes it probed:
 *
 * <ul>
 *   <li><b>{@code whole_index_zero}</b> (FR-015) means {@code artifactCount == 0} <i>by construction</i>,
 *       so {@code ImpactReadModel}'s {@code artifactExists} guard returns {@code impact.artifact_not_found}
 *       before the suppression is ever consulted. On that shape the arm cannot fire, and that is
 *       correct: the honest answer to "what depends on X" when X is not in the index is "X is not in
 *       the index", not a coverage lecture.</li>
 *   <li><b>{@code census_missing}</b> (FR-037) is deliberately OUTSIDE the 337 code set
 *       ({@code CoverageAbsencePredicateTest#censusMissingIsNotInTheAbsenceSet}), by FR-033's own
 *       sentence "Only the demoting ERROR code of FR-010 may be registered".</li>
 * </ul>
 *
 * <p>What that does <b>not</b> establish is unreachability, and the requirement is not recorded as
 * unreachable: a coverage violation has a THIRD kind, {@code recorded_failure} (FR-014 —
 * {@code IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE}), where an extractor's run status is
 * {@code FAILED} on a generation that still holds artifacts. That is the shape where an absence claim
 * is both possible and untrustworthy, which is precisely the shape FR-033 was written for. It is also
 * the shape {@code CoverageServiceFixture.demotingCensus()} already builds — a {@code FAILED} extractor
 * row beside a producing one, over two real artifacts and one real edge — so the arm was reachable all
 * along and merely undemonstrated. This file demonstrates it.
 *
 * <p>The negative control is load-bearing: without it, a suppression that fired unconditionally would
 * pass every positive cell here while silently deleting the honest zero from every healthy project.
 */
class CoverageImpactSuppressionTest {

    @Test
    void aRecordedFailureViolationSuppressesTheHonestZeroAndNamesTheCoverageViolation(
            @TempDir Path project) {
        RetrievalService service = invalidByRecordedFailure(project);
        assertThat(service.status().freshness()).isEqualTo("INVALID");

        // HEAD calls TAIL and nothing calls HEAD, so the dependent set is genuinely empty. On a healthy
        // generation that is an honest zero; on this one it is a claim the evidence cannot support.
        ImpactResult result = service.impact(CoverageServiceFixture.HEAD);

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .as("the artifact must be FOUND — an artifact_not_found return would mean the cell "
                        + "proved nothing about the suppression at all")
                .doesNotContain("impact.artifact_not_found")
                .doesNotContain("impact.no_dependents")
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(result.impacted()).isEmpty();
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.INVALID);
    }

    @Test
    void multiOriginOwnershipCheckPreservesPublishedInvalidEvidence(@TempDir Path project) {
        var service = invalidByRecordedFailure(project);
        var query = new io.effective.retrieval.core.api.model.ImpactQuery(
                null, java.util.List.of(CoverageServiceFixture.TAIL), null, false, null, null);
        var result = service.impact(query);

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.INVALID);
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("retrieval.stale_generation");
        assertThat(result.impacted()).extracting(h -> h.artifactId()).containsExactly(CoverageServiceFixture.HEAD);
        assertThat(result.origins().identity().artifactGeneration()).isEqualTo(service.status().artifactGenerationId());
    }

    @Test
    void theSuppressionDiagnosticCarriesTheCensusFigureFrThirtyThreeDemands(@TempDir Path project) {
        // FR-033: "The suppression message MUST carry the census figure (FR-004), so the agent is told
        // HOW MUCH was indexed, not merely that the answer is unreliable." A suppression that only
        // suppressed would satisfy the cell above and fail the requirement.
        RetrievalService service = invalidByRecordedFailure(project);

        Diagnostic violation = service.impact(CoverageServiceFixture.HEAD).diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow();

        assertThat(violation.details())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND,
                        IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE)
                .containsKeys(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR,
                        IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR);
    }

    @Test
    void aHealthyGenerationKeepsItsHonestZero(@TempDir Path project) {
        // The control. This is the claim 337 exists to PRESERVE where it is true; a suppression keyed on
        // anything broader than the violation would erase it everywhere.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.healthyCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());
        assertThat(service.status().freshness()).isEqualTo("FRESH");

        ImpactResult result = service.impact(CoverageServiceFixture.HEAD);

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.no_dependents")
                .doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void aMissingArtifactAnswersNotFoundEvenOnAViolatingGeneration(@TempDir Path project) {
        // The recorded limit, asserted rather than described — and asserted on a generation that IS
        // violating, so it isolates the existence guard rather than the verdict. whole_index_zero is
        // the degenerate case of exactly this: with zero artifacts EVERY id misses the guard, which is
        // why the suppression cannot fire on that shape. "Not in this index" is the honest answer there;
        // a suppression message would imply the index was consulted for dependents and declined.
        RetrievalService service = invalidByRecordedFailure(project);

        ImpactResult result = service.impact("java.class:fixture.NotInThisIndex");

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.artifact_not_found")
                .doesNotContain("impact.no_dependents");
    }

    /** FR-014's recorded-failure violation: a FAILED extractor row on a generation that HAS artifacts. */
    private static RetrievalService invalidByRecordedFailure(Path project) {
        return CoverageServiceFixture.serviceWith(project, CoverageCensus.CENSUS_SCHEMA_VERSION,
                CoverageServiceFixture.demotingCensus(), CoverageServiceFixture.healthyKinds(),
                CoverageServiceFixture.healthyLinkTypes());
    }
}
