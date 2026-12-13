package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T012b (FR-007).
 *
 * <p>Verifies the T019b migration of {@code bfsPaths} + {@code neighborLinks}, which feature 326
 * moved off {@code RetrievalService} onto {@link TraverseReadModel}: BFS uses pre-built
 * endpoint→Link side-maps
 * (constructed O(E) once at the start of the traversal call) instead of
 * iterating {@code snapshot.links()} per BFS hop (the legacy
 * O(E × hops) pattern).
 *
 * <p>Test strategy: build a fixture where the source node has a small
 * neighborhood (degree 2) but the snapshot contains a large number of
 * unrelated links. If the migrated implementation correctly uses the
 * pre-built side-maps, the BFS expands only along the source's actual
 * neighbors — which is what the existing correctness contract requires.
 * The test asserts BFS produces exactly the expected paths regardless of
 * total link count.
 *
 * <p>Note: this test cannot directly assert "no per-hop link iteration"
 * because {@code neighborLinks} is private and Mockito is not on the
 * classpath. The behavioral guarantee here (correct paths on a noisy
 * graph) is the same observable property the FR-007 migration provides.
 */
class RetrievalServiceNeighborLinksAdjacencyDrivenTest {

    @TempDir
    Path projectRoot;

    @Test
    void traverseFindsCorrectPathsAmidLargeUnrelatedLinkBackground() {
        // Source has 2 direct neighbors; 100 additional links exist between
        // unrelated artifacts. The legacy linksBySource iteration would walk
        // all 102 links per BFS hop. The migrated bfsPaths builds the side-
        // maps once at entry and resolves the source's neighbors in O(degree).
        Artifact source = artifact("java.class:Source");
        Artifact neighbor1 = artifact("java.class:Neighbor1");
        Artifact neighbor2 = artifact("java.class:Neighbor2");
        List<Artifact> artifacts = new ArrayList<>(List.of(source, neighbor1, neighbor2));
        List<Link> links = new ArrayList<>(List.of(
                link(source.id(), neighbor1.id(), "calls"),
                link(source.id(), neighbor2.id(), "calls")));
        // 100 unrelated links between background nodes
        for (int i = 0; i < 100; i++) {
            Artifact bgA = artifact("java.class:BgA" + i);
            Artifact bgB = artifact("java.class:BgB" + i);
            artifacts.add(bgA);
            artifacts.add(bgB);
            links.add(link(bgA.id(), bgB.id(), "calls"));
        }

        RetrievalService service = wiredService(artifacts, links);

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(source.id(), null, 2, 10, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));

        // BFS should expand to exactly the 2 direct neighbors. The 100
        // unrelated links must not affect the result.
        assertThat(result.paths()).hasSize(2);
        assertThat(result.paths()).extracting(p -> p.artifactIds().get(p.artifactIds().size() - 1))
                .containsExactlyInAnyOrder(neighbor1.id(), neighbor2.id());
    }

    @Test
    void traverseReverseDirectionUsesLinksByTargetSideMap() {
        // BFS in REVERSE direction needs the linksByTarget side-map. Source
        // has 1 incoming link; unrelated links must not pollute the result.
        Artifact source = artifact("java.class:Source");
        Artifact predecessor = artifact("java.class:Predecessor");
        List<Artifact> artifacts = new ArrayList<>(List.of(source, predecessor));
        List<Link> links = new ArrayList<>(List.of(
                link(predecessor.id(), source.id(), "calls")));
        for (int i = 0; i < 50; i++) {
            Artifact bgA = artifact("java.class:BgA" + i);
            Artifact bgB = artifact("java.class:BgB" + i);
            artifacts.add(bgA);
            artifacts.add(bgB);
            links.add(link(bgA.id(), bgB.id(), "calls"));
        }

        RetrievalService service = wiredService(artifacts, links);

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(source.id(), null, 2, 10, Set.of(),
                        RetrievalService.TraverseDirection.REVERSE));

        assertThat(result.paths()).hasSize(1);
        assertThat(result.paths().get(0).artifactIds())
                .containsExactly(source.id(), predecessor.id());
    }

    private RetrievalService wiredService(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("gen-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-27T00:00:00Z"));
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
