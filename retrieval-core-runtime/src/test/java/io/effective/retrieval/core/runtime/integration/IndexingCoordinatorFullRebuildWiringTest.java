package io.effective.retrieval.core.runtime.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.MonolithFixtureBuilder;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 270 (diff-gate Important #1): end-to-end guard on the COORDINATOR WIRING. The unit suites
 * exercise {@link LuceneArtifactSearch#indexFullRebuildToWorkspace} directly, so a regression that
 * restored {@code index()} + {@code save()} on the {@code --force} branch of
 * {@code IndexingCoordinator.doIndex} would not fail them. This test drives a real full rebuild
 * through the coordinator with a recording {@link LuceneArtifactSearch} and asserts the direct-to-disk
 * method is taken and the legacy {@code index()}/{@code save()} pair is NOT.
 */
class IndexingCoordinatorFullRebuildWiringTest {

    @TempDir
    Path projectRoot;

    @Test
    void fullRebuildBranchInvokesDirectToDiskAndNotLegacyIndexPlusSave() throws Exception {
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .build();
        RecordingArtifactSearch spy = new RecordingArtifactSearch();
        IndexingCoordinator coordinator = new IndexingCoordinator(spy, new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new OneClassPlugin()));

        coordinator.index(projectRoot); // first index over a fresh root => full-rebuild branch

        assertThat(spy.fullRebuildCalls).as("direct-to-disk full rebuild must be taken").isEqualTo(1);
        assertThat(spy.legacyIndexCalls).as("legacy index() must NOT run on the --force path").isZero();
        assertThat(spy.legacySaveCalls)
                .as("legacy save()/storedDocuments() must NOT run on the --force path").isZero();
        // The persisted index built via the new path is actually usable.
        assertThat(spy.getById("java.class:orders.OrderService")).isPresent();
    }

    /** Records which persist path the coordinator drives; delegates to the real behavior. */
    private static final class RecordingArtifactSearch extends LuceneArtifactSearch {
        private int fullRebuildCalls;
        private int legacyIndexCalls;
        private int legacySaveCalls;

        @Override
        public synchronized void indexFullRebuildToWorkspace(Path workspace, List<Artifact> artifacts,
                String generationId) {
            fullRebuildCalls++;
            super.indexFullRebuildToWorkspace(workspace, artifacts, generationId);
        }

        @Override
        public synchronized void index(List<Artifact> newArtifacts, String generationId) {
            legacyIndexCalls++;
            super.index(newArtifacts, generationId);
        }

        @Override
        public synchronized void save(Path workspace) {
            legacySaveCalls++;
            super.save(workspace);
        }
    }

    /** Minimal plugin: emits exactly one {@code java.class} artifact, no links. */
    private static final class OneClassPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("one-class-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(orderServiceArtifact()));
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of();
        }

        private Artifact orderServiceArtifact() {
            Evidence evidence = new Evidence("one-class-fixture",
                    "orders/src/main/java/OrderService.java", 1, 1, "class OrderService", "fixture",
                    Confidence.EXACT);
            return new Artifact("java.class:orders.OrderService", "java.class", "orders", "OrderService",
                    "orders.OrderService", "OrderService", "OrderService",
                    "orders/src/main/java/OrderService.java:L1-L1", Map.of(), "one-class-fixture",
                    "fixture-generation", List.of(evidence));
        }
    }
}
