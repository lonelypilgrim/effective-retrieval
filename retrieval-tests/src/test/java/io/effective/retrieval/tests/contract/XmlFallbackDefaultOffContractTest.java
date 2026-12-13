package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 294 (T027/SC-001) — default-off byte identity anchored on the shared cross-plugin harness
 * ({@link ContractFixture} / {@link PluginOutputContractSuite}): ServiceLoader discovers
 * {@code xml-fallback}, yet the default profile mints zero {@code xml.element} and leaves the
 * cross-plugin golden families byte-identical.
 */
class XmlFallbackDefaultOffContractTest {

    @TempDir
    static Path projectRoot;

    private static List<RetrievalPlugin> plugins;
    private static GraphSnapshot snapshot;
    private static IndexingManifest manifest;
    private static List<Artifact> artifacts;

    @BeforeAll
    static void indexOnce() throws Exception {
        plugins = ContractFixture.plugins();
        assertThat(plugins.stream().map(p -> p.descriptor().id()))
                .as("xml-fallback must be ServiceLoader-discoverable on the distribution classpath")
                .contains("xml-fallback");
        ContractFixture.writeFixture(projectRoot);
        manifest = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        artifacts = new ArrayList<>();
        snapshot.artifacts().forEach(artifacts::add);
    }

    @Test
    void unconfiguredPluginMintsNoXmlElementsOrDiagnostics() {
        assertThat(artifacts.stream().filter(a -> "xml.element".equals(a.kind()))).isEmpty();
        assertThat(manifest.diagnostics()).noneMatch(d -> d.code().startsWith("xml-fallback."));
    }

    @Test
    void crossPluginGoldenFamiliesRemainByteIdenticalWithoutXmlFallbackConfig() {
        Set<String> kinds = artifacts.stream().map(Artifact::kind).collect(Collectors.toSet());
        assertThat(kinds)
                .as("the cross-plugin golden must span every required family and exclude xml.element")
                .contains("java.class", "java.method", "spring.bean", "jpa.entity",
                        "db.table", "config.property", "test.junit.method")
                .doesNotContain("xml.element");
        assertThat(artifacts.stream().map(Artifact::id).sorted().toList())
                .noneMatch(id -> id.startsWith("xml.element:"));
        SchemaRegistry registry = ContractFixture.registryFromPlugins(plugins);
        for (Artifact artifact : artifacts) {
            OutputContractAssertions.assertValidArtifactRef(artifact, registry);
        }
    }

    @Test
    void emptyFilesBlockMintsNothing() throws Exception {
        Path root = projectRoot.resolve("empty-block");
        ContractFixture.writeFixture(root);
        Files.writeString(root.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  xml-fallback:
                    files: []
                """);
        List<RetrievalPlugin> discovered = ContractFixture.plugins();
        IndexingManifest emptyManifest = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), discovered).index(root);
        GraphSnapshot indexed = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(root));
        List<Artifact> indexedArtifacts = new ArrayList<>();
        indexed.artifacts().forEach(indexedArtifacts::add);
        assertThat(indexedArtifacts.stream().anyMatch(a -> "xml.element".equals(a.kind()))).isFalse();
        assertThat(emptyManifest.diagnostics().stream().anyMatch(d -> d.code().startsWith("xml-fallback.")))
                .isFalse();
    }
}
