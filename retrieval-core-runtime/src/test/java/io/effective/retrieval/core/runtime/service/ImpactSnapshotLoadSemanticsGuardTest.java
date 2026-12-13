package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 327 FR-011 — the impact snapshot load stays the DIRECT
 * {@code graphSnapshotStore.load(graphSnapshotPath(projectRoot))} expression, never a
 * {@code resolveActiveSnapshot()}-shaped wrapper.
 *
 * <h2>Impact's contract is NOT traverse's, and that distinction is the point of this file</h2>
 *
 * 326's equivalent guard asserts that a failing load <b>propagates</b>. Impact does not propagate:
 * its own catch arm ({@code ImpactReadModel:168-171}) maps {@code RuntimeException} to
 * {@code GenerationFreshnessState.STALE} plus a {@code retrieval.stale_generation} diagnostic
 * reading "Graph snapshot is missing or unreadable." and returns normally. This feature's spec
 * originally carried traverse's wording; a guard written to it would have asserted propagation and
 * gone RED against <b>correct</b> code. The pre-impl gate caught that, and this javadoc exists so
 * the next person does not re-import the wrong contract.
 *
 * <p>What the forbidden wrapper does instead: {@code resolveActiveSnapshot()}
 * ({@code RetrievalService:1907}) null-guards its collaborators, probes {@code Files.exists}, and
 * swallows {@code RuntimeException} into {@code null}. Routed through it, the catch arm never fires
 * and impact proceeds on a {@code null} snapshot.
 *
 * <h2>Measured, and it corrected this feature's own spec</h2>
 *
 * FR-011 predicted a "silent empty / altered diagnostics" failure. That is <b>wrong</b>. The
 * sabotage run shows the wrapper produces a loud {@link NullPointerException} —
 * {@code snapshotIsStale(null)} dereferences {@code snapshot.graphGenerationId()} — so the
 * degradation is a crash, not a silent one. The direct load still matters; the stated reason did not
 * survive measurement.
 *
 * <p>Equally: this guard is <b>not</b> the only test that reddens under that sabotage.
 * {@code ImpactAnalysisTest.givenLoadedSnapshotGenerationDiffersFromLuceneImpactReportsStale} errors
 * too — but for an unrelated reason. Its {@code StaleGraphSnapshotStore} fixture never writes a
 * snapshot file, so the wrapper's {@code Files.exists} probe returns false and yields null before
 * any load is attempted. That is a fixture-shape accident, not an observation of load-failure
 * semantics. This guard remains the test that isolates the contract: a real snapshot file on disk,
 * a store whose {@code load} throws, and an assertion on the STALE arm that failure produces.
 *
 * <p>RED demonstrated against a wrapper-shaped load — transcripts in
 * {@code specs/327-retrieval-service-read/evidence.md}.
 */
class ImpactSnapshotLoadSemanticsGuardTest {

    @TempDir
    Path projectRoot;

    /** A store whose {@code load} always throws, standing in for a corrupt or unreadable snapshot. */
    private static final class ThrowingGraphSnapshotStore extends GraphSnapshotStore {
        static final String BOOM = "snapshot load failed (fixture)";

        @Override
        public GraphSnapshot load(Path path) {
            throw new IllegalStateException(BOOM);
        }
    }

    @Test
    void aFailingSnapshotLoadSurfacesAsStaleRatherThanAnAlteredOrSilentResult() {
        // The snapshot file is written by a REAL store first, so what fails here is the LOAD and not
        // the file being absent. A resolveActiveSnapshot()-shaped wrapper returns null for both, and
        // the two causes must stay distinguishable (326's lesson, carried forward).
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair()
                .index(projectRoot, new ThrowingGraphSnapshotStore());

        ImpactResult result = service.impact(ImpactGuardFixture.ORIGIN_ID);

        assertThat(result.freshnessState())
                .as("impact catches the load failure and degrades to STALE — it does NOT propagate, "
                        + "which is where impact's contract differs from traverse's")
                .isEqualTo(GenerationFreshnessState.STALE);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .as("the catch arm's diagnostic must survive the extraction; a wrapper that swallows "
                        + "the failure into null never reaches this arm")
                .contains("retrieval.stale_generation");
        assertThat(result.diagnostics()).extracting(Diagnostic::message)
                .contains("Graph snapshot is missing or unreadable.");
        assertThat(result.impacted())
                .as("a failed load yields no hops")
                .isEmpty();
    }

    @Test
    void aHealthyLoadStillReturnsTheDependents() {
        // The negative control. Without it, an implementation that reported STALE unconditionally
        // would pass the assertions above.
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair().index(projectRoot);

        ImpactResult result = service.impact(ImpactGuardFixture.ORIGIN_ID);

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.impacted()).hasSize(2);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("retrieval.stale_generation");
    }
}
