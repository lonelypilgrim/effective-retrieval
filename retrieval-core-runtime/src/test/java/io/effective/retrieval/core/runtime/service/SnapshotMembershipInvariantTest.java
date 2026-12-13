package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 197 (T008, FR-006 last clause) — pins the BY-CONSTRUCTION membership invariant the
 * corrected truth-table rests on, production-independent of the inversion (these facts hold before
 * AND after):
 *
 * <ol>
 *   <li>the {@code InMemoryGraphSnapshot} builder DROPS any link whose source or target id is not a
 *       registered artifact ({@code InMemoryGraphSnapshot.java:154-165}), emitting the
 *       {@code graph_snapshot.dangling_link_dropped} stderr note;</li>
 *   <li>flow and impact traversals over such a snapshot can therefore NEVER serve the dangling id —
 *       every served step target / impact hop is snapshot-present by construction;</li>
 *   <li>{@code RetrievalService.getArtifact}'s exact-id Lucene hit SHORT-CIRCUITS
 *       ({@code :1329-1331}): a Lucene-present/snapshot-absent id never reaches the legacy resolve
 *       (the FR-006(ii) membership case, constructible only at the getArtifact level).</li>
 * </ol>
 */
@Sequential // mutates System.err
class SnapshotMembershipInvariantTest {

    private static final String DANGLING_ID = "java.class:fixture.NeverRegistered";

    @TempDir
    Path projectRoot;

    @Test
    void builderDropsDanglingLinkAndEmitsTheStderrNote() {
        Artifact source = TraversalTailFixture.artifact("java.class:fixture.Src", "java.class", "Src",
                "fixture.Src", "role.entry", "src/fixture/Src.java:L1-L3");
        Link dangling = TraversalTailFixture.link(source.id(), DANGLING_ID, "calls");
        GraphSnapshotStore store = new GraphSnapshotStore();

        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        GraphSnapshot snapshot;
        try {
            System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
            snapshot = store.build(TraversalTailFixture.GENERATION, TraversalTailFixture.GENERATION,
                    List.of(source), List.of(dangling));
        } finally {
            System.setErr(originalErr);
        }

        assertThat(captured.toString(StandardCharsets.UTF_8))
                .contains("graph_snapshot.dangling_link_dropped")
                .contains(DANGLING_ID);
        assertThat(snapshot.linksFrom(source.id())).isEmpty();
        assertThat(snapshot.neighborsIn(DANGLING_ID)).isEmpty();
        assertThat(snapshot.linkCount()).isZero();
        assertThat(snapshot.exists(DANGLING_ID)).isFalse();
    }

    @Test
    void flowAndImpactTraversalsNeverServeTheDanglingTargetId() {
        Artifact source = TraversalTailFixture.artifact("java.class:fixture.Src", "java.class", "Src",
                "fixture.Src", "role.entry", "src/fixture/Src.java:L1-L3");
        Artifact kept = TraversalTailFixture.artifact("java.class:fixture.Kept", "java.class", "Kept",
                "fixture.Kept", "role.service", "src/fixture/Kept.java:L1-L3");
        List<Link> links = List.of(
                TraversalTailFixture.link(source.id(), DANGLING_ID, "calls"),
                TraversalTailFixture.link(source.id(), kept.id(), "calls"),
                TraversalTailFixture.link(DANGLING_ID, kept.id(), "calls"));

        TraversalTailFixture.CountingLuceneArtifactSearch lucene =
                new TraversalTailFixture.CountingLuceneArtifactSearch();
        lucene.index(List.of(source, kept), TraversalTailFixture.GENERATION);
        GraphSnapshotStore store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                store.build(TraversalTailFixture.GENERATION, TraversalTailFixture.GENERATION,
                        List.of(source, kept), links));
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(TraversalTailFixture.GENERATION, 2, Map.of(), List.of(), List.of(),
                        "2026-06-11T08:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store,
                manifestStore, projectRoot);

        var flow = service.explainFlow(source.id());
        assertThat(flow.steps()).extracting(FlowStep::artifactId).containsExactly(kept.id());
        assertThat(flow.steps()).extracting(FlowStep::artifactId).doesNotContain(DANGLING_ID);

        var impact = service.impact(kept.id());
        assertThat(impact.impacted()).extracting(ImpactHop::artifactId).containsExactly(source.id());
        assertThat(impact.impacted()).extracting(ImpactHop::artifactId).doesNotContain(DANGLING_ID);
    }

    @Test
    void lucenePresentSnapshotAbsentExactIdHitShortCircuitsWithoutLegacyResolve() {
        // A legacy-SHAPED db.table id stored in Lucene under that EXACT id: getArtifact must return
        // it from the exact-id hit WITHOUT consulting findByLegacyId (RetrievalService:1329-1331).
        Artifact exactLegacyShaped = TraversalTailFixture.artifact("db.table:exact_hit", "db.table",
                "EXACT_HIT", "EXACT_HIT", null, "db/exact.sql:L1-L2");
        TraversalTailFixture.CountingLuceneArtifactSearch lucene =
                new TraversalTailFixture.CountingLuceneArtifactSearch();
        lucene.index(List.of(exactLegacyShaped), TraversalTailFixture.GENERATION);
        GraphSnapshotStore store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                store.build(TraversalTailFixture.GENERATION, TraversalTailFixture.GENERATION,
                        List.of(), List.of()));   // snapshot-ABSENT
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(TraversalTailFixture.GENERATION, 1, Map.of(), List.of(), List.of(),
                        "2026-06-11T08:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store,
                manifestStore, projectRoot);

        lucene.resetCounters();
        var resolved = service.getArtifact("db.table:exact_hit");

        assertThat(resolved).isPresent();
        assertThat(resolved.orElseThrow().id()).isEqualTo("db.table:exact_hit");
        assertThat(lucene.getByIdCalls.get()).isEqualTo(1);
        assertThat(lucene.findByLegacyIdCalls.get())
                .as("exact-id hit must short-circuit BEFORE the legacy resolve")
                .isZero();
    }
}
