package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 326 FR-013 / FR-013a — the traverse snapshot load must stay DIRECT.
 *
 * <h2>The substitution this exists to stop</h2>
 *
 * The traverse path loads its snapshot with a bare
 * {@code graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot))}. Sitting nearby is
 * {@code RetrievalService.resolveActiveSnapshot()}, which is already on
 * feature 325's callback seam and looks like the obvious thing to reuse. It is not the same call:
 *
 * <pre>
 *   if (projectRoot == null || graphSnapshotStore == null) return null;
 *   if (!Files.exists(snapshotPath)) return null;
 *   try { return graphSnapshotStore.load(snapshotPath); }
 *   catch (RuntimeException ex) { return null; }        // &lt;-- swallows
 * </pre>
 *
 * Routing traverse through it converts a propagated load failure into a {@code null} snapshot, which
 * then silently skips the {@code whyNot} classification at the former `:2676` and returns a
 * differently-shaped envelope. A behaviour change wearing the costume of a cleanup — and one no
 * existing test would catch, because no existing test makes the store throw.
 *
 * <p>Demonstrated RED against a {@code resolveActiveSnapshot()}-shaped wrapper during
 * implementation — see {@code specs/326-graph-traversal-read/evidence.md}.
 *
 * <h2>Feature 345 (T032): the scope narrows by exactly one named case</h2>
 *
 * <p>Propagation is no longer unconditional. Feature 337 already carved out the implausible arm, and
 * 345 adds the {@code INVALID} one: admitting an {@code INVALID} generation past the read-through guard
 * opens the load path for it, so without a matching widen of the catch, traverse would THROW on a
 * generation that merely lost its snapshot. The two propagation cells below therefore pin propagation
 * on a generation that is neither implausible NOR {@code INVALID} — which is what their manifest is —
 * and {@link #anInvalidGenerationDegradesInsteadOfPropagating()} pins the carve-out beside them.
 * That pin CHANGE is deliberate, not a regression, and no cell was deleted to make room for it.
 */
class TraverseSnapshotLoadFailureGuardTest {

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
    void aFailingSnapshotLoadPropagatesRatherThanDegradingToAnEmptyResult() {
        RetrievalService service = serviceWithThrowingStore();

        assertThatThrownBy(() -> service.traverse(walk()))
                .as("the traverse path loads the snapshot DIRECTLY, so a store failure surfaces to "
                        + "the caller; if this stops throwing, the load was routed through a "
                        + "resolveActiveSnapshot()-shaped wrapper that swallows into null")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(ThrowingGraphSnapshotStore.BOOM);
    }

    @Test
    void theSameFailureIsVisibleThroughTheSnapshotBearingFacadeToo() {
        // traverse() and traverseWithSnapshot() share one implementation, and it is the latter that
        // owns the snapshot contract — pin both so a future split cannot fix one and drop the other.
        RetrievalService service = serviceWithThrowingStore();

        assertThatThrownBy(() -> service.traverseWithSnapshot(walk()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(ThrowingGraphSnapshotStore.BOOM);
    }

    @Test
    void anInvalidGenerationDegradesInsteadOfPropagating() {
        // Feature 345 (T032, plan F1(iii)) — the one named case carved out of the two cells above.
        // The manifest carries the census-schema marker with NO census, so the generation is INVALID
        // via index.census_missing; the store still throws. Degrading is required precisely BECAUSE the
        // read-through guard now admits this generation: an admission without a matching catch turns a
        // coverage demotion into a crash on every traverse of a generation that also lost its snapshot.
        RetrievalService service = serviceWithThrowingStore(CoverageCensus.CENSUS_SCHEMA_VERSION);

        RetrievalService.TraverseResult result = service.traverse(walk());

        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics()).contains(IndexDiagnosticCodes.CENSUS_MISSING);
    }

    @Test
    void aHealthyLoadStillReturnsAPinnedSnapshot() {
        // The negative control: without it, an implementation that threw unconditionally would pass
        // both assertions above.
        RetrievalService.TraverseWithSnapshot envelope =
                TraverseGolden326Fixture.healthy(projectRoot).traverseWithSnapshot(walk());

        assertThat(envelope.snapshot())
                .as("a healthy traverse pins the exact snapshot the BFS walked (feature 182)")
                .isNotNull();
    }

    private RetrievalService serviceWithThrowingStore() {
        return serviceWithThrowingStore(null);
    }

    /** @param censusMarker feature 345: {@code null} is the legacy generation; a value is FR-037. */
    private RetrievalService serviceWithThrowingStore(Integer censusMarker) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(TraverseGolden326Fixture.artifacts(), "gen-1");
        // A real snapshot file must exist, so the failure under test is the LOAD and not a missing
        // file — a resolveActiveSnapshot() wrapper would return null for both, and the two causes
        // must stay distinguishable.
        GraphSnapshotStore realStore = new GraphSnapshotStore();
        realStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                realStore.build("gen-1", "gen-1", TraverseGolden326Fixture.artifacts(),
                        TraverseGolden326Fixture.links()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", TraverseGolden326Fixture.artifacts().size(), Map.of(),
                        List.of(), List.of(), List.of(), "2026-08-12T00:00:00Z", Map.of(), Map.of(), 0,
                        Map.of(), List.of(), 0L, 0, Map.of(), null, null, null, censusMarker, null));
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new ThrowingGraphSnapshotStore(), manifestStore, projectRoot);
    }

    private static RetrievalService.TraverseQuery walk() {
        return new RetrievalService.TraverseQuery(TraverseGolden326Fixture.CHAIN_HEAD, null, 0, 0,
                Set.of(), RetrievalService.TraverseDirection.FORWARD);
    }
}
