package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class RuntimeEntrypointFixture {
    private final Path projectRoot;

    private RuntimeEntrypointFixture(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    public static RuntimeEntrypointFixture at(Path projectRoot) {
        return new RuntimeEntrypointFixture(projectRoot);
    }

    public Path projectRoot() {
        return projectRoot;
    }

    public Path workspacePath() {
        return IndexingCoordinator.workspacePath(projectRoot);
    }

    public Path writeFile(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content == null ? "" : content);
        return file;
    }

    public RetrievalService serviceWith(RetrievalPlugin... plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(search, graphStore, manifestStore,
                List.of(plugins));
        return new RetrievalService(coordinator, search, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    public IndexingManifest indexWith(RetrievalPlugin... plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        return new IndexingCoordinator(search, graphStore, manifestStore, List.of(plugins)).index(projectRoot);
    }
}
