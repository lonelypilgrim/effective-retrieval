package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusteringConfig;
import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.cluster.core.DefaultClusterIndexingStep;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ClusterLifecycleTest {

    @TempDir
    Path projectRoot;

    @Test
    void indexingProducesClusterSnapshotAndServiceIsNotStale() throws Exception {
        // Feature 371: clustering takes an explicit scope rather than merging live contributions.
        // Same two link types and same two artifact kinds this test always used.
        ClusteringLinkScope registry = new ClusteringLinkScope(
                Map.of("calls", LinkTypeTier.STRUCTURAL_MEDIUM, "reads", LinkTypeTier.DATA_ACCESS),
                Map.of("java.class", "test-plugin", "db.table", "test-plugin"));
        ClusteringConfig config = ClusteringConfig.defaults();
        DefaultClusterIndexingStep clusterStep = new DefaultClusterIndexingStep(registry, config);

        // Build infrastructure
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();

        // Three artifacts connected so they form at least one cluster (minClusterSize=3)
        List<Artifact> artifacts = List.of(
                artifact("java.class:com.example.OrderController"),
                artifact("java.class:com.example.OrderService"),
                artifact("db.table:ORDERS")
        );
        List<Link> links = List.of(
                link("java.class:com.example.OrderController", "java.class:com.example.OrderService", "calls"),
                link("java.class:com.example.OrderService", "db.table:ORDERS", "reads")
        );

        RetrievalPlugin plugin = plugin(artifacts, links);
        IndexingCoordinator coordinator =
                new IndexingCoordinator(lucene, graphStore, manifestStore, List.of(plugin));
        coordinator.setClusterStep(clusterStep);
        // Feature 069: clustering is opt-in (default off); this lifecycle test exercises the
        // enabled path, so it opts in via the project profile.
        java.nio.file.Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n");

        // Run indexing
        IndexingManifest manifest = coordinator.index(projectRoot);

        // cluster-snapshot.json and cluster-lineage.json must exist
        Path workspacePath = projectRoot.resolve(".effective-retrieval");
        Path snapshotPath = workspacePath.resolve("cluster-snapshot.json");
        Path lineagePath = workspacePath.resolve("cluster-lineage.json");
        assertThat(snapshotPath).exists();
        assertThat(lineagePath).exists();

        // Load snapshot and verify service freshness
        ClusterPersistence persistence = new ClusterPersistence();
        ClusterSnapshot clusterSnapshot = persistence.load(workspacePath);
        DefaultClusterSnapshotService service =
                new DefaultClusterSnapshotService(clusterSnapshot, manifest.generationId());

        assertThat(service.isStale()).isFalse();
        assertThat(service.all()).isNotEmpty();

        // At least one cluster should span multiple artifact kinds (java.class + db.table)
        boolean hasMultipleKinds = service.all().stream()
                .anyMatch(c -> c.artifactKindCounts().size() >= 2);
        assertThat(hasMultipleKinds).isTrue();

        // Every artifact in the graph must have membership recorded
        assertThat(service.membershipFor("java.class:com.example.OrderController")).isPresent();
        assertThat(service.membershipFor("java.class:com.example.OrderService")).isPresent();
        assertThat(service.membershipFor("db.table:ORDERS")).isPresent();
    }

    @Test
    void disabledClusterStepLeavesNoClusterArtifacts() {
        // Verify that the default (disabled) step does not write any cluster files
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();

        List<Artifact> artifacts = List.of(artifact("java.class:com.example.Foo"));
        List<Link> links = List.of();

        IndexingCoordinator coordinator =
                new IndexingCoordinator(lucene, graphStore, manifestStore, List.of(plugin(artifacts, links)));
        // No setClusterStep call — stays disabled

        coordinator.index(projectRoot);

        Path workspacePath = projectRoot.resolve(".effective-retrieval");
        assertThat(workspacePath.resolve("cluster-snapshot.json")).doesNotExist();
        assertThat(workspacePath.resolve("cluster-lineage.json")).doesNotExist();
    }

    // ─── helpers ────────────────────────────────────────────────────────────────

    private Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String qualifiedName = id.substring(id.indexOf(':') + 1);
        String name = qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1);
        Evidence ev = new Evidence("test-producer", "Test.java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "test-module", name, qualifiedName,
                "summary " + name, name + " " + qualifiedName,
                "Test.java:1", Map.of(), "test-producer", "gen-test", List.of(ev));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence ev = new Evidence("test-producer", "Test.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link("link:" + sourceId + ":" + type + ":" + targetId,
                sourceId, targetId, type, Confidence.INFERRED,
                type, Map.of(), "test-producer", "gen-test", List.of(ev));
    }

    private RetrievalPlugin plugin(List<Artifact> artifacts, List<Link> links) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("test-plugin", "1.0",
                        List.of(), List.of(),
                        List.of("java.class", "db.table"),
                        List.of("calls", "reads"),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> artifacts);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(ctx -> links);
            }
        };
    }
}
