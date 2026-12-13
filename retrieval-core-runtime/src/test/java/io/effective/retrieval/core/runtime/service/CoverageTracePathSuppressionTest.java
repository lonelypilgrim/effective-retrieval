package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (final-review I2) — F1 on the two surfaces the feature missed.
 *
 * <p>{@code TraverseReadModel:143} was fixed during the feature;
 * {@code RetrievalService.tracePath} and {@code RetrievalService.describeStructure} carried the
 * identical defect and were not. Both published {@code retrieval.stale_generation} — and
 * {@code describeStructure} published it with the message <i>"Lucene and graph generations differ."</i>
 * — for a generation that is CURRENT and merely incomplete. On an {@code INVALID} generation the
 * generations do not differ; the statement is simply false.
 *
 * <p>The second cell is the one that matters most. Widening an early return WITHOUT widening what the
 * success path reports trades one false statement for a worse one: the walk then runs and publishes
 * {@code "FRESH"} for a generation three other surfaces call {@code INVALID}. That is the trap
 * {@code TraverseReadModel:219} guards with the same {@code invalidDemoted} disjunct, and it was
 * introduced and caught inside this remediation.
 */
class CoverageTracePathSuppressionTest {

    @Test
    void tracePathWalksAnInvalidGenerationAndNamesTheViolationRatherThanStaleness(
            @TempDir Path project) {
        RetrievalService service = invalidByViolation(project);
        assertThat(service.status().freshness()).isEqualTo("INVALID");

        RetrievalService.TracePathResult result =
                service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL);

        // The search ACTUALLY RAN. Without this the cell passes against an implementation that
        // short-circuits to an empty hop list and merely relabels the reason.
        assertThat(result.hops()).isNotEmpty();
        assertThat(result.diagnostics())
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION)
                .doesNotContain("retrieval.stale_generation");
    }

    @Test
    void tracePathReportsTheGenerationsOwnAggregateAndNeverCallsItFresh(@TempDir Path project) {
        RetrievalService service = invalidByViolation(project);

        RetrievalService.TracePathResult result =
                service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL);

        assertThat(result.hops()).isNotEmpty();
        assertThat(result.freshness())
                .as("a generation that was READ THROUGH is reported at its own freshness; admitting it "
                        + "past the early return while still hard-coding \"FRESH\" on the success path "
                        + "replaces a false staleness claim with a false freshness claim")
                .isEqualTo("INVALID");
    }

    @Test
    void tracePathDegradesRatherThanThrowingWhenAnAdmittedGenerationLostItsSnapshot(
            @TempDir Path project) {
        // Admitting a demoted generation past a guard that used to short-circuit it opens the snapshot
        // load. Without the scoped catch, a generation that is both demoted AND missing its snapshot
        // THROWS out of trace_path instead of degrading.
        RetrievalService service = invalidByViolation(project);
        CoverageServiceFixture.deleteSnapshot(project);

        RetrievalService.TracePathResult result =
                service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL);

        assertThat(result.hops()).isEmpty();
        assertThat(result.diagnostics())
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION)
                .doesNotContain("retrieval.stale_generation");
    }

    @Test
    void describeStructureDoesNotClaimTheGenerationsDifferOnACoverageDemotion(@TempDir Path project) {
        RetrievalService service = invalidByViolation(project);

        var structure = service.describeStructure(StructureRequest.of(CoverageServiceFixture.HEAD));

        assertThat(structure.diagnostics()).extracting(Diagnostic::message)
                .as("the Lucene and graph generations do NOT differ on an INVALID generation")
                .doesNotContain("Lucene and graph generations differ.");
    }

    @Test
    void aHealthyGenerationIsUntouchedOnBothSurfaces(@TempDir Path project) {
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.healthyCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());

        assertThat(service.status().freshness()).isEqualTo("FRESH");

        RetrievalService.TracePathResult result =
                service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL);

        assertThat(result.hops()).isNotEmpty();
        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.diagnostics()).isEmpty();
        // describe's healthy payload is not empty — it carries an unrelated
        // artifact_structure.generic_fallback INFO for a kind with no StructureProvider — so the
        // assertion is scoped to the claim under test rather than to the whole list.
        assertThat(service.describeStructure(StructureRequest.of(CoverageServiceFixture.HEAD))
                .diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("retrieval.stale_generation");
    }

    /**
     * The control that makes the four cells above mean something. An IMPLAUSIBLE generation (feature
     * 337) is non-{@code FRESH} for a reason that is NOT a coverage demotion, so both surfaces must go
     * on saying what they always said. A widen that fired on "not FRESH" unconditionally — or on the
     * wrong predicate — passes every cell above and silently deletes the staleness signal here.
     */
    @Test
    void aNonFreshGenerationThatIsNotCoverageDemotedKeepsItsStalenessClaimOnBothSurfaces(
            @TempDir Path project) {
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.healthyCensus(),
                CoverageServiceFixture.implausibleKinds(), CoverageServiceFixture.implausibleLinkTypes());

        assertThat(service.status().freshness()).isNotEqualTo("FRESH");
        assertThat(io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry
                .demotesToInvalid(service.status().diagnostics()))
                .as("precondition: non-FRESH for a NON-coverage reason")
                .isFalse();

        assertThat(service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL)
                .diagnostics()).contains("retrieval.stale_generation");
        assertThat(service.describeStructure(StructureRequest.of(CoverageServiceFixture.HEAD))
                .diagnostics()).extracting(Diagnostic::message)
                .contains("Lucene and graph generations differ.");
    }

    private static RetrievalService invalidByViolation(Path project) {
        return CoverageServiceFixture.serviceWith(project, CoverageCensus.CENSUS_SCHEMA_VERSION,
                CoverageServiceFixture.demotingCensus(), CoverageServiceFixture.healthyKinds(),
                CoverageServiceFixture.healthyLinkTypes());
    }
}
