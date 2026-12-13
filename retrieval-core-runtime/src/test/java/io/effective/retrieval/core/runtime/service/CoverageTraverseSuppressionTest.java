package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T031 = A8, plus T031a's FR-037 arm) — {@code traverse} on an {@code INVALID} generation.
 *
 * <h2>What F1 is</h2>
 *
 * <p>{@code TraverseReadModel}'s early return fires for any generation that is not {@code FRESH}, not
 * drifted and not implausible, and it publishes the single reason {@code retrieval.stale_generation}.
 * An {@code INVALID} generation satisfies all three conditions, so before this feature traverse would
 * have short-circuited it to an empty path list and told the agent it was STALE — a false statement
 * about a generation that is perfectly current and merely incomplete, and the exact masking SC-009
 * exists to detect.
 *
 * <h2>Why T031a exists as a separate arm</h2>
 *
 * <p>{@code index.census_missing} is deliberately kept OUT of 337's negative-claim-suppression
 * registration, so an admission guard keyed on the suppression code set leaves the FR-037 shape still
 * taking the early return. That is F1 surviving its own fix on a second code. Cell 3 is what stops the
 * cheap repair — adding {@code census_missing} to the 337 set — from passing: admission and suppression
 * are two decisions, and this file asserts they disagree.
 */
class CoverageTraverseSuppressionTest {

    // ---------------------------------------------------------------- T031: the coverage-ERROR arm

    @Test
    void anInvalidGenerationWalksAndNamesTheCoverageViolationRatherThanStaleness(@TempDir Path project) {
        RetrievalService service = invalidByViolation(project);

        assertThat(service.status().freshness()).isEqualTo("INVALID");

        RetrievalService.TraverseResult result =
                service.traverse(CoverageServiceFixture.walk(CoverageServiceFixture.HEAD,
                        CoverageServiceFixture.TAIL));

        // The walk ACTUALLY RAN. Without this the cell would pass against an implementation that
        // short-circuited to an empty list and merely relabelled the reason.
        assertThat(result.paths()).isNotEmpty();
        assertThat(result.diagnostics())
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION)
                .doesNotContain("retrieval.stale_generation");
    }

    @Test
    void anInvalidGenerationWithAnUnloadableSnapshotDegradesAndKeepsItsReason(@TempDir Path project) {
        RetrievalService service = invalidByViolation(project);
        CoverageServiceFixture.deleteSnapshot(project);

        RetrievalService.TraverseResult result =
                service.traverse(CoverageServiceFixture.walk(CoverageServiceFixture.HEAD,
                        CoverageServiceFixture.TAIL));

        assertThat(result.paths()).isEmpty();
        // Admitting the verdict at the early return opens the load path, so the degrade must be widened
        // in the SAME change or traverse throws instead of degrading.
        assertThat(result.diagnostics()).contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void explainRelatedReplacesNoPathWithAnIndexClaimOnACoverageViolation(@TempDir Path project) {
        // The List<String> path. ExplainRelatedFormatter tests a list of CODES and never calls the
        // List<Diagnostic> predicate, so a Diagnostic-only widen leaves this surface behind while every
        // other cell in this file passes.
        RetrievalService service = invalidByViolation(project);
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(service, null);

        ProofTrace trace = formatter.formatTargetMode(
                ExplainRelatedRequest.of(CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason()).isEqualTo(WhyNot.ABSENCE_NOT_TRUSTWORTHY);
    }

    @Test
    void aHealthyCensusLeavesTraverseExactlyAsItWas(@TempDir Path project) {
        // The negative control. A widen that fired unconditionally would pass every cell above and
        // silently rewrite the answer for every healthy project.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.healthyCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());

        assertThat(service.status().freshness()).isEqualTo("FRESH");

        RetrievalService.TraverseResult result =
                service.traverse(CoverageServiceFixture.walk(CoverageServiceFixture.HEAD,
                        CoverageServiceFixture.TAIL));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    // ------------------------------------------------------- T031a: the FR-037 census-missing arm

    @Test
    void aCensusMissingGenerationAlsoWalksAndNamesItsOwnCode(@TempDir Path project) {
        RetrievalService service = invalidByCensusMissing(project);

        assertThat(service.status().freshness()).isEqualTo("INVALID");

        RetrievalService.TraverseResult result =
                service.traverse(CoverageServiceFixture.walk(CoverageServiceFixture.HEAD,
                        CoverageServiceFixture.TAIL));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.diagnostics())
                .contains(IndexDiagnosticCodes.CENSUS_MISSING)
                .doesNotContain("retrieval.stale_generation");
    }

    @Test
    void aCensusMissingDegradeDoesNotAssertStaleness(@TempDir Path project) {
        RetrievalService service = invalidByCensusMissing(project);
        CoverageServiceFixture.deleteSnapshot(project);

        RetrievalService.TraverseResult result =
                service.traverse(CoverageServiceFixture.walk(CoverageServiceFixture.HEAD,
                        CoverageServiceFixture.TAIL));

        assertThat(result.paths()).isEmpty();
        // The degraded list is built from the reasons ACTUALLY present. A demoter-only degrade that
        // still asserted retrieval.stale_generation would be F1 reinstated inside the catch.
        assertThat(result.diagnostics())
                .contains(IndexDiagnosticCodes.CENSUS_MISSING)
                .doesNotContain("retrieval.stale_generation");
    }

    @Test
    void censusMissingIsAdmittedWithoutEverBecomingASuppressionCode(@TempDir Path project) {
        // The cell that separates the right fix from the cheap one. A build that repaired the two cells
        // above by adding index.census_missing to 337's absence-unreliable set passes both and fails
        // here — admission and suppression are two decisions about two different questions.
        RetrievalService service = invalidByCensusMissing(project);
        java.util.List<io.effective.retrieval.core.api.model.Diagnostic> diagnostics =
                service.status().diagnostics();

        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(diagnostics)).isTrue();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(diagnostics)).isFalse();
        assertThat(StructuralPlausibilityRegistry.implausible(diagnostics)).isFalse();
    }

    private static RetrievalService invalidByViolation(Path project) {
        return CoverageServiceFixture.serviceWith(project, CoverageCensus.CENSUS_SCHEMA_VERSION,
                CoverageServiceFixture.demotingCensus(), CoverageServiceFixture.healthyKinds(),
                CoverageServiceFixture.healthyLinkTypes());
    }

    /** Marker PRESENT, census ABSENT — the FR-037 shape (T047 / F3b). */
    private static RetrievalService invalidByCensusMissing(Path project) {
        return CoverageServiceFixture.serviceWith(project, CoverageCensus.CENSUS_SCHEMA_VERSION, null,
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());
    }

}
