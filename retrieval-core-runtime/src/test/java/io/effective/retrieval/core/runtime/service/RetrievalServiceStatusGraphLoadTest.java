package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalServiceStatusGraphLoadTest {
    @TempDir
    Path projectRoot;

    /**
     * Status should derive graphGenerationId from the manifest rather than loading the full graph
     * snapshot. This test wires a fake GraphSnapshotStore that throws AssertionError if load() is
     * called during status().
     *
     * <p>The test will FAIL (before T033) because status() currently calls graphSnapshotStore.load().
     * After T033, status() must derive graphGenerationId from the manifest, so load() is never called.
     */
    @Test
    void statusDoesNotLoadGraphSnapshotWhenManifestIsPresent() throws Exception {
        writeProject(projectRoot);
        // First: do a real index with a normal factory so the manifest and Lucene artifacts are written
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        RetrievalStatus indexed = factory.create(projectRoot).indexProject(projectRoot);

        // Wire a fake GraphSnapshotStore that throws AssertionError if load() is called
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        GraphSnapshotStore noLoadStore = new GraphSnapshotStore() {
            @Override
            public GraphSnapshot load(Path file) {
                throw new AssertionError("status() must not load the full snapshot");
            }
        };
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        RetrievalService service = new RetrievalService(null, search, new GraphTraversalService(),
                noLoadStore, manifestStore, projectRoot);

        RetrievalStatus status = service.status();

        assertThat(status.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        assertThat(status.graphGenerationId()).isEqualTo(indexed.graphGenerationId());
        assertThat(status.freshness()).isNotEqualTo("NOT_INDEXED");
    }

    /**
     * loadStoredIndex should be idempotent: the second call on the same generation must not invoke
     * artifactSearch.load() again.
     *
     * <p>The test will FAIL (before T033) because no idempotency guard exists inside loadStoredIndex.
     * After T033, the guard checks currentGenerationId() vs manifest and skips the load.
     */
    @Test
    void loadStoredIndexIsIdempotentWhenGenerationMatches() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        factory.create(projectRoot).indexProject(projectRoot);

        // Use a counting LuceneArtifactSearch wrapper to observe load() calls
        AtomicInteger loadCallCount = new AtomicInteger();
        LuceneArtifactSearch countingSearch = new LuceneArtifactSearch() {
            @Override
            public synchronized void loadLive(Path workspace) {
                loadCallCount.incrementAndGet();
                super.loadLive(workspace);
            }
        };
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        RetrievalService service = new RetrievalService(null, countingSearch, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);

        service.loadStoredIndex(projectRoot);
        service.loadStoredIndex(projectRoot);

        assertThat(loadCallCount.get())
                .as("second loadStoredIndex call must be a no-op via the idempotency guard")
                .isEqualTo(1);
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>orders</module>
                  </modules>
                </project>
                """);
        write(root.resolve("orders/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>jar</packaging>
                </project>
                """);
        write(root.resolve("orders/src/main/java/OrderQuery.java"), "class OrderQuery {}");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("status-graph-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:orders.OrderQuery",
                    "java.class", "orders", "OrderQuery", "orders.OrderQuery", "OrderQuery",
                    "OrderQuery", "orders/src/main/java/OrderQuery.java:L1-L1", Map.of(),
                    "status-graph-fixture", "fixture-generation", List.of(new Evidence(
                    "status-graph-fixture", "orders/src/main/java/OrderQuery.java", 1, 1,
                    "class OrderQuery", "fixture", Confidence.EXACT)))));
        }
    }
}
