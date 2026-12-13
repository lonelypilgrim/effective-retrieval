package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class IndexingCoordinatorMultiModuleProfileTest {
    @TempDir
    Path projectRoot;

    @Test
    void passesSameMavenInferredEffectiveProfileToArtifactAndLinkExtractors() throws Exception {
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .mainResource("orders", "mappers/OrderMapper.xml", "<mapper namespace=\"OrderMapper\"/>")
                .build();
        CapturingPlugin plugin = new CapturingPlugin();
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugin));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(plugin.extractionProfiles).hasSize(1);
        assertThat(plugin.linkProfiles).hasSize(1);
        assertThat(plugin.extractionProfiles.getFirst()).isEqualTo(plugin.linkProfiles.getFirst());
        assertThat(plugin.extractionProfiles.getFirst().sourceRoots()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.source", List.of("orders/src/main/java"),
                "resource.main", List.of("orders/src/main/resources")));
        assertThat(manifest.diagnostics()).extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.producer())
                .contains("profile.source_root_inferred:indexing-coordinator");
        assertThat(manifest.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("maven-inferred", 2));
    }

    private static final class CapturingPlugin implements RetrievalPlugin {
        private final List<ProjectProfile> extractionProfiles = new ArrayList<>();
        private final List<ProjectProfile> linkProfiles = new ArrayList<>();

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("capture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of(this::extract);
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(this::link);
        }

        private List<Artifact> extract(Path root, ExtractionContext context) {
            extractionProfiles.add(context.projectProfile());
            return List.of(artifact("java.class:orders.OrderService"));
        }

        private List<Link> link(LinkContext context) {
            linkProfiles.add(context.projectProfile());
            return List.of();
        }

        private Artifact artifact(String id) {
            Evidence evidence = new Evidence("capture", "orders/src/main/java/OrderService.java", 1, 1,
                    "class OrderService", "fixture", Confidence.EXACT);
            return new Artifact(id, "java.class", "orders", "OrderService", "orders.OrderService",
                    "OrderService", "OrderService", evidence.sourcePath() + ":L1-L1", Map.of(),
                    "capture", "fixture-generation", List.of(evidence));
        }
    }
}
