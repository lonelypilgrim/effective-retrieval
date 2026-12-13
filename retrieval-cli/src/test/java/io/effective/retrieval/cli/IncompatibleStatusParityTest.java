package io.effective.retrieval.cli;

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
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T026, FR-008/SC-004): the structured INCOMPATIBLE status is byte-equivalent on the equivalent
 * fields between the MCP {@code index_status} surface and the CLI status surface for the SAME on-disk index —
 * freshness, diagnostic code, every {@code details} key/value, and remediation must agree field-for-field.
 */
@Sequential // mutates user.dir
class IncompatibleStatusParityTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void mcpAndCliReportIdenticalIncompatibleStatusFields() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        Files.createDirectories(root.resolve("src/main/java"));
        Files.writeString(root.resolve("src/main/java/OrderQuery.java"), "class OrderQuery {}");
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())).create(root).indexProject(root);
        // Tamper the fingerprint so the on-disk index is INCOMPATIBLE on both surfaces.
        setFingerprint(root, "1", "10.1", "effective-retrieval/1");

        // CLI surface — status() resolves the read root from user.dir.
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        RetrievalStatus cliStatus;
        String previousUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", root.toString());
        try {
            cliStatus = cli.status();
        } finally {
            System.setProperty("user.dir", previousUserDir);
        }

        // MCP surface — indexStatus(Path) via the manifest-derived fast path.
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        RetrievalStatus mcpStatus = mcp.indexStatus(root);

        assertThat(cliStatus.freshness()).isEqualTo("INCOMPATIBLE");
        assertThat(mcpStatus.freshness()).isEqualTo("INCOMPATIBLE");

        Diagnostic cliDiag = incompatibleDiagnostic(cliStatus);
        Diagnostic mcpDiag = incompatibleDiagnostic(mcpStatus);
        assertThat(cliDiag.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        assertThat(mcpDiag.code()).isEqualTo(cliDiag.code());
        // Field-for-field details parity.
        assertThat(mcpDiag.details()).isEqualTo(cliDiag.details());
        // Spot-check the load-bearing fields are present and equal.
        assertThat(cliDiag.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_VERSION_MISMATCH);
        assertThat(cliDiag.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_FOUND_LUCENE, "10.1");
        assertThat(cliDiag.details().get(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_REMEDIATION))
                .isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_REMEDIATION_TEXT);
    }

    private static Diagnostic incompatibleDiagnostic(RetrievalStatus status) {
        return status.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code()))
                .findFirst().orElseThrow();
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
            return new PluginDescriptor("parity-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:OrderQuery",
                    "java.class", "root", "OrderQuery", "OrderQuery", "OrderQuery", "OrderQuery",
                    "src/main/java/OrderQuery.java:L1-L1", Map.of(), "parity-fixture", "fixture-generation",
                    List.of(new Evidence("parity-fixture", "src/main/java/OrderQuery.java", 1, 1,
                            "class OrderQuery", "fixture", Confidence.EXACT)))));
        }
    }
}
