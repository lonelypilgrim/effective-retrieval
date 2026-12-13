package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 331 (ROADMAP #143) — regression pins for the two failure modes the phase decomposition
 * actually exhibited or left unguarded.
 *
 * <p>Neither test asserts the SHAPE of the decomposition. TQ-001 forbids that: a test that counts or
 * names phase methods restates the diff and gates nothing. Both tests here assert behaviour that a
 * wrong decomposition silently changes.
 */
class IndexingCoordinatorPhaseCarrierTest {

    @TempDir
    Path projectRoot;

    /**
     * The link phase REBINDS {@code artifacts} — once from role assignment, once from dedup-by-id —
     * and rebinding a parameter does not reach the caller. The first decomposition returned only the
     * links, so both rebindings were silently dropped.
     *
     * <p><b>The identity gate did not catch this.</b> Three corpora across seven cells compared CLEAN
     * with the defect present, because those corpora never produced a duplicate id and already
     * carried the role field. This pins the case they cannot reach.
     */
    @Test
    void artifactsRebound_byDedupInTheLinkPhase_reachTheServedManifest() {
        Artifact first = artifact("java.class:Duplicated", "java.class", "Duplicated");
        Artifact duplicate = artifact("java.class:Duplicated", "java.class", "Duplicated");
        Artifact other = artifact("java.class:Other", "java.class", "Other");
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(plugin("dup-emitter", List.of((root, context) -> List.of(first, duplicate, other)))));

        IndexingManifest manifest = coordinator.index(projectRoot);

        // Two artifacts, not three: the dedup-by-id rebinding survived the link phase. When it did
        // not, the duplicate reached the snapshot build and threw
        // "duplicate artifact id at handle 1".
        assertThat(manifest.artifactCount()).isEqualTo(2);
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 2));
    }

    /**
     * The same rebinding, via role assignment rather than dedup: every served artifact must carry an
     * architectural role. Losing the rebinding produced artifacts with an EMPTY field map.
     */
    @Test
    void artifactsRebound_byRoleAssignmentInTheLinkPhase_reachTheServedIndex() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Artifact service = artifact("java.class:OrderService", "java.class", "OrderService");
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(plugin("java-source", List.of((root, context) -> List.of(service)))));

        coordinator.index(projectRoot);

        Artifact served = lucene.getById(service.id()).orElseThrow();
        assertThat(served.fields()).containsKey(ArchitecturalRole.FIELD);
    }

    /**
     * D2: the no-op short-circuit must stay an early {@code return}, not become a flag consulted by
     * later phases. Encoding it as a flag makes "skip everything" a property of every later call site
     * instead of one statement.
     *
     * <p>A production run cannot reach the NOOP decision at all — {@code allProducersPerFileSafe} is
     * computed over the REGISTERED plugin list, which always contains non-{@code PER_FILE_SAFE}
     * producers (feature 331, T006). So this asserts the observable consequence that holds on every
     * reachable path: a re-index with nothing changed must not invent artifacts or lose the ones it
     * already had, whichever branch the planner selects.
     */
    @Test
    void reIndexingAnUnchangedTreeIsStableAcrossWhicheverBranchThePlannerSelects() {
        Artifact stable = artifact("java.class:Stable", "java.class", "Stable");
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(plugin("java-source", List.of((root, context) -> List.of(stable)))));

        IndexingManifest first = coordinator.index(projectRoot);
        IndexingManifest second = coordinator.index(projectRoot);

        assertThat(second.artifactCount()).isEqualTo(first.artifactCount());
        assertThat(second.kindCounts()).containsExactlyInAnyOrderEntriesOf(first.kindCounts());
        assertThat(second.linkCount()).isEqualTo(first.linkCount());
    }

    /**
     * FR-008 freezes every reported duration, and D3 keeps the marks on one {@code PhaseClock}
     * because the reported spans are DIFFERENCES BETWEEN MARKS.
     *
     * <p>The per-phase spans are logged, not exposed on the manifest, so this pins the property that
     * IS observable: the reported elapsed time must lie within the wall-clock duration of the call
     * that produced it. {@code >= 0} alone would be a vague assertion — it passes for any mark read
     * from the wrong phase as long as the subtraction happens to be positive. Bounding it above is
     * what makes a mark taken from a later phase, or a clock reused across runs, fail here.
     */
    @Test
    void reportedElapsedTimeLiesWithinTheWallClockDurationOfTheRunThatProducedIt() {
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(plugin("java-source",
                        List.of((root, context) -> List.of(artifact("java.class:A", "java.class", "A"))))));

        long beforeMillis = System.nanoTime() / 1_000_000L;
        IndexingManifest manifest = coordinator.index(projectRoot);
        long wallClockMillis = (System.nanoTime() / 1_000_000L) - beforeMillis;

        assertThat(manifest.elapsedMillis())
                .isGreaterThanOrEqualTo(0L)
                .isLessThanOrEqualTo(wallClockMillis);
    }

    /**
     * D2: the no-op short-circuit MUST stay an early {@code return} in {@code doIndex}, not become a
     * flag consulted by later phases.
     *
     * <p>The NOOP decision needs EVERY registered producer to declare {@code PER_FILE_SAFE}
     * (`IncrementalIndexingPlan`), which no production run satisfies — `maven` alone is enough to
     * defeat it (feature 331, T006), so the branch is production-dead and the corpus-level identity
     * gate can never reach it. A single-plugin fixture that DOES declare the capability is the only
     * way to execute the wiring at all.
     *
     * <p>The observable signature of taking the short-circuit is that the run reports the EXISTING
     * generation rather than minting a new one. If the early return were replaced by a flag, the
     * later phases would still run and re-stamp a fresh generation id — which is exactly what this
     * asserts against.
     */
    @Test
    void aNoChangeReRunOverOnlyPerFileSafeProducersReportsTheExistingGeneration() {
        Artifact stable = artifact("java.class:Stable", "java.class", "Stable");
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(perFileSafePlugin("safe-only", List.of((root, context) -> List.of(stable)))));

        IndexingManifest first = coordinator.index(projectRoot);
        IndexingManifest second = coordinator.index(projectRoot);

        assertThat(second.generationId()).isEqualTo(first.generationId());
        assertThat(second.artifactCount()).isEqualTo(first.artifactCount());
    }

    /** A plugin declaring PER_FILE_SAFE, so `allProducersPerFileSafe` can be true for one run. */
    private RetrievalPlugin perFileSafePlugin(String id, List<ArtifactExtractor> artifactExtractors) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
                        List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return artifactExtractors;
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private RetrievalPlugin plugin(String id, List<ArtifactExtractor> artifactExtractors) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return artifactExtractors;
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private Artifact artifact(String id, String kind, String name) {
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 3, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, "com.example." + name, "summary " + name,
                "search " + name, evidence.sourcePath() + ":L1-L3", Map.of(), "test", "fixture-generation",
                List.of(evidence));
    }
}
