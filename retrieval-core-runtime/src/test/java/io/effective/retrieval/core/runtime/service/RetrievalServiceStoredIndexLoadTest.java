package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalServiceStoredIndexLoadTest {
    @TempDir
    Path projectRoot;

    @Test
    void freshServiceLoadsPersistedLuceneGraphAndManifestWithoutReindexing() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderQuery.java"), "class OrderQuery {}");
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        RetrievalStatus indexed = factory.create(projectRoot).indexProject(projectRoot);

        RetrievalService freshService = factory.create(projectRoot);
        RetrievalStatus loaded = freshService.loadStoredIndex(projectRoot);

        assertThat(loaded.freshness()).isEqualTo("FRESH");
        assertThat(loaded.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        assertThat(loaded.graphGenerationId()).isEqualTo(indexed.graphGenerationId());
        List<RankedResult> results = freshService.searchArtifacts("OrderQuery", "java.class", "orders",
                RetrievalControls.defaults());
        assertThat(results).extracting(RankedResult::artifactId)
                .containsExactly("java.class:orders.OrderQuery");
    }

    @Test
    void freshServiceReportsNotIndexedWhenStoredGenerationIsMissing() {
        RetrievalService freshService = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot);

        RetrievalStatus loaded = freshService.loadStoredIndex(projectRoot);

        assertThat(loaded.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(loaded.diagnostics()).extracting("code")
                .containsExactly("index.not_indexed");
    }

    @Test
    void freshServiceReportsPartialWhenGraphSnapshotIsMissing() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderQuery.java"), "class OrderQuery {}");
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        factory.create(projectRoot).indexProject(projectRoot);
        Files.delete(IndexingCoordinator.graphSnapshotPath(projectRoot));

        RetrievalStatus loaded = factory.create(projectRoot).loadStoredIndex(projectRoot);

        assertThat(loaded.freshness()).isEqualTo("PARTIAL");
        assertThat(loaded.diagnostics()).extracting("code")
                .containsExactly("index.partial_index");
    }

    @Test
    void freshServiceReportsIncompatibleWhenGraphSnapshotCannotBeParsed() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderQuery.java"), "class OrderQuery {}");
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        factory.create(projectRoot).indexProject(projectRoot);
        Files.writeString(IndexingCoordinator.graphSnapshotPath(projectRoot), "{not-json");

        RetrievalStatus loaded = factory.create(projectRoot).loadStoredIndex(projectRoot);

        assertThat(loaded.freshness()).isEqualTo("INCOMPATIBLE");
        assertThat(loaded.diagnostics()).extracting("code")
                .containsExactly("index.incompatible_index");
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
            return List.of((root, context) -> List.of(new Artifact("java.class:orders.OrderQuery",
                    "java.class", "orders", "OrderQuery", "orders.OrderQuery", "OrderQuery",
                    "OrderQuery", "orders/src/main/java/OrderQuery.java:L1-L1", Map.of(), "fixture",
                    "fixture-generation", List.of(new Evidence("fixture",
                    "orders/src/main/java/OrderQuery.java", 1, 1, "class OrderQuery", "fixture",
                    Confidence.EXACT)))));
        }
    }
}
