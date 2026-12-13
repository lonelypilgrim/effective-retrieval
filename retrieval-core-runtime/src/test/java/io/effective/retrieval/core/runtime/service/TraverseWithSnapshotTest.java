package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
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
 * Feature 182 (T006a / R1 must-fix #1) — {@code traverseWithSnapshot} returns BOTH a
 * {@code TraverseResult} identical to the public {@code traverse(query)} (same BFS, not forked) AND the
 * EXACT pinned {@code GraphSnapshot} the BFS walked, so the formatter's per-hop {@code linksFrom} +
 * {@code exists} checks resolve against ONE generation-pinned instance (no second
 * {@code graphSnapshotStore.load}, no between-loads reindex race).
 */
class TraverseWithSnapshotTest {
    @TempDir
    Path projectRoot;

    @Test
    void resultIsIdenticalToPublicTraverse() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        Artifact c = artifact("a:3");
        RetrievalService service = wiredService(List.of(a, b, c),
                List.of(link(a.id(), b.id(), "calls"), link(b.id(), c.id(), "calls")));
        RetrievalService.TraverseQuery query = new RetrievalService.TraverseQuery(
                a.id(), c.id(), 5, 3, Set.of(), RetrievalService.TraverseDirection.FORWARD);

        RetrievalService.TraverseResult viaPublic = service.traverse(query);
        RetrievalService.TraverseWithSnapshot withSnap = service.traverseWithSnapshot(query);

        assertThat(withSnap.result()).isEqualTo(viaPublic);
        assertThat(withSnap.result().paths()).hasSize(1);
        assertThat(withSnap.result().paths().get(0).artifactIds())
                .containsExactly(a.id(), b.id(), c.id());
    }

    @Test
    void snapshotIsPresentAndResolvesHopLinksAndEndpointExistence() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        RetrievalService service = wiredService(List.of(a, b),
                List.of(link(a.id(), b.id(), "calls")));
        RetrievalService.TraverseQuery query = new RetrievalService.TraverseQuery(
                a.id(), b.id(), 5, 3, Set.of(), RetrievalService.TraverseDirection.FORWARD);

        RetrievalService.TraverseWithSnapshot withSnap = service.traverseWithSnapshot(query);
        GraphSnapshot snapshot = withSnap.snapshot();

        assertThat(snapshot).as("the pinned snapshot the BFS walked is returned").isNotNull();
        // The formatter re-derives the hop Link against THIS instance — it must be present here.
        assertThat(snapshot.linksFrom(a.id())).anySatisfy(l -> {
            assertThat(l.type()).isEqualTo("calls");
            assertThat(l.targetId()).isEqualTo(b.id());
        });
        assertThat(snapshot.exists(a.id())).isTrue();
        assertThat(snapshot.exists(b.id())).isTrue();
        assertThat(snapshot.exists("a:absent")).isFalse();
    }

    @Test
    void freshnessShortCircuitReturnsNullSnapshotAndResultMatchesTraverse() {
        // Not indexed (no manifest/snapshot saved) → short-circuits before a snapshot is loaded.
        RetrievalService service = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        RetrievalService.TraverseQuery query = new RetrievalService.TraverseQuery(
                "a:1", "a:2", 5, 3, Set.of(), RetrievalService.TraverseDirection.FORWARD);

        RetrievalService.TraverseWithSnapshot withSnap = service.traverseWithSnapshot(query);

        assertThat(withSnap.snapshot()).as("no snapshot loaded on a freshness short-circuit").isNull();
        assertThat(withSnap.result()).isEqualTo(service.traverse(query));
    }

    @Test
    void multiPathResultIsIdenticalToPublicTraverseAndSharesTheSnapshot() {
        Artifact a = artifact("a:1");
        Artifact b1 = artifact("a:b1");
        Artifact b2 = artifact("a:b2");
        Artifact z = artifact("a:z");
        RetrievalService service = wiredService(List.of(a, b1, b2, z),
                List.of(link(a.id(), b1.id(), "calls"), link(b1.id(), z.id(), "calls"),
                        link(a.id(), b2.id(), "calls"), link(b2.id(), z.id(), "calls")));
        RetrievalService.TraverseQuery query = new RetrievalService.TraverseQuery(
                a.id(), z.id(), 5, 5, Set.of(), RetrievalService.TraverseDirection.FORWARD);

        RetrievalService.TraverseWithSnapshot withSnap = service.traverseWithSnapshot(query);
        assertThat(withSnap.result()).isEqualTo(service.traverse(query));
        assertThat(withSnap.result().paths()).hasSize(2);
        // The pinned snapshot resolves the hop links for BOTH paths.
        assertThat(withSnap.snapshot().linksFrom(a.id())).hasSize(2);
    }

    @Test
    void linkTypeFilterIsHonouredOnTheSharedPath() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        RetrievalService service = wiredService(List.of(a, b),
                List.of(link(a.id(), b.id(), "reads"), link(a.id(), b.id(), "writes")));
        RetrievalService.TraverseWithSnapshot reads = service.traverseWithSnapshot(
                new RetrievalService.TraverseQuery(a.id(), b.id(), 3, 5, Set.of("reads"),
                        RetrievalService.TraverseDirection.FORWARD));
        assertThat(reads.result().paths()).hasSize(1);
        assertThat(reads.result().paths().get(0).linkTypes()).containsExactly("reads");
    }

    @Test
    void blankFromReturnsNullSnapshotAndInvalidIdDiagnostic() {
        RetrievalService service = wiredService(List.of(artifact("a:1")), List.of());
        RetrievalService.TraverseWithSnapshot withSnap = service.traverseWithSnapshot(
                new RetrievalService.TraverseQuery("", "a:1", 5, 3, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));
        assertThat(withSnap.snapshot()).isNull();
        assertThat(withSnap.result().diagnostics()).containsExactly("traverse.invalid_artifact_id");
    }

    private RetrievalService wiredService(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("gen-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-25T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, "src/" + id + ".java", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/" + id + ".java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String sourceId, String targetId, String type) {
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type,
                Confidence.EXACT, "test link", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/link.xml", 4, 4, "", "fixture", Confidence.EXACT)));
    }
}
