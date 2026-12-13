package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalRuntimeFactoryTest {
    @TempDir
    Path projectRoot;

    @Test
    void createsWiredServiceThatIndexesAndPersistsCoherentGenerations() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderService.java"), "class OrderService {}");
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot);

        RetrievalStatus status = service.indexProject(projectRoot);

        assertThat(status.artifactGenerationId()).startsWith("generation-");
        assertThat(status.graphGenerationId()).isEqualTo(status.artifactGenerationId());
        assertThat(status.freshness()).isEqualTo("FRESH");
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot))
                .orElseThrow();
        assertThat(manifest.generationId()).isEqualTo(status.artifactGenerationId());
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 1));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot))
                .graphGenerationId()).isEqualTo(status.graphGenerationId());
    }

    @Test
    void reportsActivePluginIdsFromRuntimeAssembly() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));

        assertThat(factory.activePluginIds())
                .containsExactly("fixture")
                .doesNotContain("sql-schema", "properties", "junit");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:orders.OrderService",
                    "java.class", "orders", "OrderService", "orders.OrderService", "OrderService",
                    "OrderService", "orders/src/main/java/OrderService.java:L1-L1", Map.of(), "fixture",
                    "fixture-generation", List.of(new Evidence("fixture",
                    "orders/src/main/java/OrderService.java", 1, 1, "class OrderService", "fixture",
                    Confidence.EXACT)))));
        }
    }
}
