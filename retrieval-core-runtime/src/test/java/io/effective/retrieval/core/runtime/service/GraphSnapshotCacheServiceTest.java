package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 136 — service-level proof that the {@link CachingGraphSnapshotStore} is exercised through the
 * real read-model path ({@code impact}) AND that a re-index (snapshot rewrite) is observed end-to-end
 * (the cache never serves a stale graph). The unit test proves "parsed once"; this proves wired +
 * invalidation through a tool call.
 */
class GraphSnapshotCacheServiceTest {

    @TempDir
    Path projectRoot;

    @Test
    void impactObservesAReindexedGraphThroughTheCachingStore() {
        CachingGraphSnapshotStore graphStore = new CachingGraphSnapshotStore();
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();

        Artifact table = artifact("db.table:orders");
        Artifact service = artifact("java.class:com.example.OrderServiceImpl");
        Artifact controller = artifact("java.class:com.example.OrderController");
        // Lucene holds all three from the start; only the GRAPH (links) changes across the re-index.
        lucene.index(List.of(table, service, controller), "gen-1");
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", 3, Map.of(), List.of(), List.of(), "2026-05-27T00:00:00Z"));

        // Generation 1 graph: only service --reads--> table.
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", List.of(table, service, controller),
                        List.of(link(service.id(), table.id(), "reads"))));
        RetrievalService svc = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);

        ImpactResult first = svc.impact(table.id());
        ImpactResult firstAgain = svc.impact(table.id());  // cache hit on the unchanged snapshot
        assertThat(first.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:com.example.OrderServiceImpl");
        assertThat(firstAgain.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:com.example.OrderServiceImpl");

        // Re-index: rewrite the snapshot with an ADDED edge (controller --reads--> table). More links ⇒
        // a larger file ⇒ a deterministic cache miss on the next read.
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", List.of(table, service, controller),
                        List.of(link(service.id(), table.id(), "reads"),
                                link(controller.id(), table.id(), "reads"))));

        ImpactResult afterReindex = svc.impact(table.id());
        // The cache reloaded the rewritten snapshot — the new edge is observed, no stale serve.
        assertThat(afterReindex.impacted()).extracting(ImpactHop::artifactId)
                .contains("java.class:com.example.OrderController",
                        "java.class:com.example.OrderServiceImpl");
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", name, name, "summary " + name,
                name, "src/" + name + ".java", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String from, String to, String type) {
        Evidence evidence = new Evidence("test", "src/link.xml", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT, "fixture",
                Map.of(), "test", "gen-1", List.of(evidence));
    }
}
