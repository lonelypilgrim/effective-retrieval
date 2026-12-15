package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;

/** Publish the small 531 graph through the real receipt protocol, without a reusable fact cache. */
public final class ImpactPublicationFixture {
    private ImpactPublicationFixture() {}

    public static RetrievalService indexed(Path root, GraphSnapshotStore graphs, String generation) {
        var lucene = new LuceneArtifactSearch();
        var service = ImpactOriginsGraphFixture.indexed(root, List.of(), List.of(), lucene, graphs, generation);
        lucene.save(IndexingCoordinator.workspacePath(root));
        publish(root, generation);
        return service;
    }

    public static void publish(Path root, String generation) {
        var workspace = IndexingCoordinator.workspacePath(root);
        var pending = GenerationPublication.begin(workspace, generation, generation);
        GenerationPublication.complete(workspace, pending, true);
    }

    public static Runnable startCheck(Path root) {
        var workspace = IndexingCoordinator.workspacePath(root);
        var checking = GenerationPublication.beginChecking(workspace, GenerationPublication.inspect(root));
        if (checking == null) throw new IllegalStateException("Expected reusable publication");
        return () -> GenerationPublication.completeCheck(workspace, checking);
    }

    public static void interrupt(Path root, String generation) {
        GenerationPublication.begin(IndexingCoordinator.workspacePath(root), generation, generation);
    }
}
