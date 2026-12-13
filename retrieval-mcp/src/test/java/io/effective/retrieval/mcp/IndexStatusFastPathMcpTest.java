package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T025, FR-013): an incompatible index whose manifest exists, reached via the MCP
 * {@code indexStatus(Path)} manifest-derived FAST PATH (no async job → NOT_INDEXED → manifestDerived),
 * returns INCOMPATIBLE (NOT a false FRESH). Asserts the fast path SPECIFICALLY — a both-FRESH bug fails this.
 */
class IndexStatusFastPathMcpTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void incompatibleManifestViaFastPathReturnsIncompatibleNotFresh() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        Files.createDirectories(root.resolve("src/main/java"));
        Files.writeString(root.resolve("src/main/java/OrderQuery.java"), "class OrderQuery {}");
        // CLI-style index so an on-disk manifest exists, then tamper the fingerprint to be incompatible.
        RetrievalService cli = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())).create(root);
        cli.indexProject(root);
        setFingerprint(root, "1", "10.1", "effective-retrieval/1");

        // A fresh MCP facade has NO async job for this root → indexStatus(Path) routes NOT_INDEXED through the
        // manifest-derived fast path.
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));

        RetrievalStatus status = facade.indexStatus(root);

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().stream()
                .filter(x -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(x.code()))
                .findFirst().orElseThrow();
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_VERSION_MISMATCH);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT);
    }

    private void setFingerprint(Path root, String engine, String lucene, String producer) throws Exception {
        Path file = IndexingCoordinator.manifestPath(root);
        ObjectNode node = (ObjectNode) MAPPER.readTree(file.toFile());
        node.put("engineIndexSchemaVersion", engine);
        node.put("luceneMajorMinor", lucene);
        node.put("producerBuild", producer);
        Files.writeString(file, MAPPER.writeValueAsString(node));
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fastpath-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:OrderQuery",
                    "java.class", "root", "OrderQuery", "OrderQuery", "OrderQuery", "OrderQuery",
                    "src/main/java/OrderQuery.java:L1-L1", Map.of(), "fastpath-fixture", "fixture-generation",
                    List.of(new Evidence("fastpath-fixture", "src/main/java/OrderQuery.java", 1, 1,
                            "class OrderQuery", "fixture", Confidence.EXACT)))));
        }
    }
}
