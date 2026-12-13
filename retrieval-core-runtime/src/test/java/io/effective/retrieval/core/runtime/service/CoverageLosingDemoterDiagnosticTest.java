package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (final review round 3, I3) — <b>a generation that is BOTH stale and coverage-violating.</b>
 *
 * <p>FR-035 fixes the total order ({@code INVALID} outranks {@code STALE}) and adds: <i>"Staleness MUST
 * remain visible when {@code INVALID} wins the field. Every losing demoter MUST still append its own
 * diagnostic."</i> {@code status()} does that. The READ surfaces did not: {@code TraverseReadModel} and
 * {@code tracePath} were admitted past their early return by {@code invalidDemoted} and then built their
 * diagnostic list from {@code demoterCodesIn(...)} alone, so a genuinely stale, coverage-violating
 * generation reported {@code INVALID} + {@code index.coverage_violation} and nothing about the mismatch.
 * The aggregate cannot recover it — by construction it shows only the winner — so the surfaces and
 * {@code status()} disagreed about one generation.
 *
 * <h2>Why the fix could not be "just add the code"</h2>
 *
 * <p>{@code ExplainRelatedFormatter}'s rule-4 staleness short-circuit fires BEFORE the path list is
 * looked at. Carrying {@code retrieval.stale_generation} onto a WALKED traverse result without guarding
 * that short-circuit would convert a completed proof into a freshness why-not and would rank staleness
 * above the verdict that outranks it — F1 masking under a second name, arriving through the fix for a
 * different finding. {@link #explainRelatedStillMakesTheCoverageClaimForAStaleAndDemotedGeneration()} is
 * what fails if the guard is dropped.
 */
class CoverageLosingDemoterDiagnosticTest {

    private static final String STALE_GENERATION = "retrieval.stale_generation";

    @Test
    void traverseCarriesBothDemotersWhenTheGenerationIsStaleAndCoverageViolating(@TempDir Path project) {
        RetrievalService service = staleAndDemoted(project);

        assertThat(service.status().freshness()).isEqualTo("INVALID");
        assertThat(service.status().diagnostics()).extracting(Diagnostic::code)
                .as("the precondition: status keeps both, which is what the read surfaces contradicted")
                .contains(STALE_GENERATION, IndexDiagnosticCodes.COVERAGE_VIOLATION);

        RetrievalService.TraverseResult result = service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL));

        assertThat(result.paths())
                .as("the walk still RUNS — this is not the early return under a new name")
                .isNotEmpty();
        assertThat(result.diagnostics())
                .contains(STALE_GENERATION, IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void traverseDegradesWithBothDemotersWhenTheSnapshotIsAlsoGone(@TempDir Path project) {
        RetrievalService service = staleAndDemoted(project);
        CoverageServiceFixture.deleteSnapshot(project);

        RetrievalService.TraverseResult result = service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL));

        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics())
                .contains(STALE_GENERATION, IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void tracePathCarriesBothDemotersToo(@TempDir Path project) {
        RetrievalService service = staleAndDemoted(project);

        RetrievalService.TracePathResult result =
                service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL);

        assertThat(result.hops()).isNotEmpty();
        assertThat(result.diagnostics())
                .contains(STALE_GENERATION, IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void aDemotedButCurrentGenerationNeverAcquiresAStalenessClaim(@TempDir Path project) {
        // The negative control, and the reason the code is read from the status rather than added
        // whenever a demoter fires. An unconditional add would pass every cell above while reinstating
        // the exact false statement F1 removed: "Lucene and graph generations differ" about a generation
        // whose generations agree.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());

        RetrievalService.TraverseResult traverse = service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL));
        RetrievalService.TracePathResult trace =
                service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL);

        assertThat(traverse.diagnostics()).doesNotContain(STALE_GENERATION);
        assertThat(trace.diagnostics()).doesNotContain(STALE_GENERATION);
    }

    @Test
    void anAbsentSnapshotIsNotAGenerationMismatchAndMustNotBorrowItsClaim(@TempDir Path project) {
        // The second negative control, and the one that caught the first draft of this fix. status()
        // emits retrieval.stale_generation for an ABSENT SNAPSHOT exactly as it does for a real
        // generation mismatch — TraverseReadModel's read-through comment calls that conflation
        // load-bearing — so a fix keyed on the diagnostic ALONE publishes "Lucene and graph generations
        // differ" about a generation whose ids are identical. Here the ids agree and only the snapshot
        // file is gone: the degrade must state its own reason and borrow nothing.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());
        CoverageServiceFixture.deleteSnapshot(project);

        assertThat(service.status().diagnostics()).extracting(Diagnostic::code)
                .as("the precondition: status DOES claim staleness here, which is what makes a "
                        + "diagnostic-only predicate look correct")
                .contains(STALE_GENERATION);
        assertThat(service.status().artifactGenerationId())
                .as("...while the generations it names are one and the same")
                .isEqualTo(service.status().graphGenerationId());

        assertThat(service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL)).diagnostics())
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION)
                .doesNotContain(STALE_GENERATION);
        assertThat(service.tracePath(CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL)
                .diagnostics())
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION)
                .doesNotContain(STALE_GENERATION);
    }

    @Test
    void explainRelatedStillMakesTheCoverageClaimForAStaleAndDemotedGeneration(@TempDir Path project) {
        // The cell that pins the guard the I3 fix required. Unguarded, the staleness code now riding the
        // walked result trips ExplainRelatedFormatter's rule-4 short-circuit, and the surface answers
        // "the index is stale" for a generation whose ACTUAL verdict is a coverage violation that
        // outranks staleness — replacing a specific true claim with a less specific one.
        RetrievalService service = staleAndDemoted(project);
        ProofTrace trace = new ExplainRelatedFormatter(service, null).formatTargetMode(
                ExplainRelatedRequest.of(CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason())
                .isEqualTo(WhyNot.ABSENCE_NOT_TRUSTWORTHY)
                .isNotEqualTo(WhyNot.STALE_GENERATION);
    }

    @Test
    void explainRelatedStillShortCircuitsOnPlainStaleness(@TempDir Path project) {
        // The control for the guard: a generation whose ONLY demoter is staleness keeps the pre-345
        // answer exactly. A guard written as "never short-circuit on staleness" would pass the cell above
        // and silently delete this behaviour for every stale project.
        RetrievalService service = stale(project, CoverageServiceFixture.healthyCensus());

        assertThat(service.status().freshness()).isEqualTo("STALE");
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(service.status().diagnostics()))
                .isFalse();

        ProofTrace trace = new ExplainRelatedFormatter(service, null).formatTargetMode(
                ExplainRelatedRequest.of(CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(trace.whyNot().reason()).isEqualTo(WhyNot.STALE_GENERATION);
    }

    // ───────────────────────────────────────────────────────────────── fixtures ──

    /** Lucene at one generation, manifest + snapshot + census at another ⇒ STALE, and demoting ⇒ INVALID. */
    private static RetrievalService staleAndDemoted(Path project) {
        return stale(project, CoverageServiceFixture.demotingCensus());
    }

    private static RetrievalService stale(Path project, CoverageCensus census) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        // The mismatch is REAL: Lucene serves a later generation than the manifest and the snapshot,
        // which is the one condition status() turns into retrieval.stale_generation. The snapshot still
        // holds the walkable edge, so an empty result would be the fix short-circuiting, not the graph.
        lucene.index(CoverageServiceFixture.artifacts(), CoverageServiceFixture.GENERATION + "-newer");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(project),
                graphStore.build(CoverageServiceFixture.GENERATION, CoverageServiceFixture.GENERATION,
                        CoverageServiceFixture.artifacts(), CoverageServiceFixture.links()));
        manifestStore.save(IndexingCoordinator.manifestPath(project),
                CoverageServiceFixture.manifest(CoverageServiceFixture.GENERATION,
                        CoverageCensus.CENSUS_SCHEMA_VERSION, census,
                        CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes()));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                project);
    }
}
