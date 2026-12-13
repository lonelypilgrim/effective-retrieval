package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.core.ClusterIndexingStep;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ClusterDisabledTest {

    @TempDir
    Path projectRoot;

    @Test
    void disabledStepWritesNoClusterFiles() {
        IndexingCoordinator coordinator = coordinator();
        coordinator.setClusterStep(ClusterIndexingStep.disabled());

        coordinator.index(projectRoot);

        Path workspace = projectRoot.resolve(".effective-retrieval");
        assertThat(workspace.resolve("cluster-snapshot.json")).doesNotExist();
        assertThat(workspace.resolve("cluster-lineage.json")).doesNotExist();
    }

    @Test
    void defaultCoordinatorHasDisabledStep() {
        IndexingCoordinator coordinator = coordinator();
        // No setClusterStep call — uses the default disabled step

        coordinator.index(projectRoot);

        Path workspace = projectRoot.resolve(".effective-retrieval");
        assertThat(workspace.resolve("cluster-snapshot.json")).doesNotExist();
        assertThat(workspace.resolve("cluster-lineage.json")).doesNotExist();
    }

    private IndexingCoordinator coordinator() {
        List<Artifact> artifacts = List.of(artifact("java.class:com.example.Foo"));
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor("test", "1.0", List.of(), List.of(),
                        List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
            }
            @Override public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> artifacts);
            }
            @Override public List<LinkExtractor> linkExtractors() {
                return List.of(ctx -> List.of());
            }
        };
        return new IndexingCoordinator(
                new LuceneArtifactSearch(),
                new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(plugin));
    }

    private Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.lastIndexOf('.') + 1);
        Evidence ev = new Evidence("test", "Foo.java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "test-module", name, name,
                "summary", name, "Foo.java:1", Map.of(), "test", "gen-test", List.of(ev));
    }
}
