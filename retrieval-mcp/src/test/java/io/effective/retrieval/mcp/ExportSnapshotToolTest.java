package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.ExportSnapshotTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T032a (Feature 094, Phase 6, X): {@link ExportSnapshotTool} — tool invocation delegates to
 * {@link McpRetrievalFacade}, is bounded with {@code maxResponseSize == 262_144} (D-3), and
 * returns coded-diagnostic failure envelopes (no raw exceptions).
 */
class ExportSnapshotToolTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path bundleDir;

    // -----------------------------------------------------------------------
    // Descriptor shape
    // -----------------------------------------------------------------------

    @Test
    void descriptorHasBoundedMaxResponseSizeAndCanonicalSchemaRef() {
        ExportSnapshotTool tool = new ExportSnapshotTool(new McpRetrievalFacade(new RetrievalService()));
        PluginToolDescriptor descriptor = tool.descriptor();

        assertThat(descriptor.name()).isEqualTo("export_snapshot");
        assertThat(descriptor.maxResponseSize()).isEqualTo(262_144); // D-3
        // Feature 176: export_snapshot is merged into manage_snapshot; the tool descriptor now points
        // at the consolidated schema.
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/manage_snapshot.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/manage_snapshot.schema.json");
    }

    @Test
    void schemaResourceExistsAndContainsSnapshotPath() throws Exception {
        // Feature 176: the consolidated manage_snapshot schema declares the snapshotPath property.
        var stream = ExportSnapshotTool.class.getClassLoader()
                .getResourceAsStream("mcp/tools/manage_snapshot.schema.json");
        assertThat(stream).as("manage_snapshot.schema.json must exist on classpath").isNotNull();
        if (stream != null) {
            String content = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(content)
                    .contains("manage_snapshot")
                    .contains("snapshotPath");
            stream.close();
        }
    }

    // -----------------------------------------------------------------------
    // Delegation and bounded payload
    // -----------------------------------------------------------------------

    @Test
    void exportSnapshotToolDelegatesToFacadeAndReturnsBoundedPayload() throws Exception {
        // Index sourceProject, then invoke the tool.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);

        McpRetrievalFacade facade = new McpRetrievalFacade(svc);
        ExportSnapshotTool tool = new ExportSnapshotTool(facade);
        Path bundlePath = bundleDir.resolve("tool-export.bundle");

        Map<String, Object> result = tool.handle(Map.of("bundlePath", bundlePath.toString()));

        assertThat(result).isNotNull();
        assertThat(result.containsKey("ok")).isTrue();
        assertThat((Boolean) result.get("ok")).isTrue();
        assertThat(Files.exists(bundlePath)).as("tool must create the bundle file").isTrue();
    }

    @Test
    void exportSnapshotToolReturnsCodedDiagnosticFailureEnvelopeNotRawException() {
        // With an unindexed (no coordinator) service — must return coded failure, not throw.
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        ExportSnapshotTool tool = new ExportSnapshotTool(facade);
        Path bundlePath = bundleDir.resolve("fail-export.bundle");

        Map<String, Object> result = tool.handle(Map.of("bundlePath", bundlePath.toString()));

        assertThat(result).isNotNull();
        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(result.containsKey("diagnostics")).isTrue();
    }

    @Test
    void exportSnapshotToolMissingBundlePathReturnsUsageError() {
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        ExportSnapshotTool tool = new ExportSnapshotTool(facade);

        // Missing required bundlePath argument — must return a bounded error
        Map<String, Object> result = tool.handle(Map.of());

        assertThat(result).isNotNull();
        assertThat(result.get("ok")).isEqualTo(false);
    }

    @Test
    void exportSnapshotToolResponseFitsWithinMaxResponseSize() throws Exception {
        // The payload must be serializable within the 262_144 bound (no oversized JSON).
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService svc = factory.create(sourceProject);
        svc.indexProject(sourceProject);

        McpRetrievalFacade facade = new McpRetrievalFacade(svc);
        ExportSnapshotTool tool = new ExportSnapshotTool(facade);
        Path bundlePath = bundleDir.resolve("bounded-export.bundle");

        Map<String, Object> result = tool.handle(Map.of("bundlePath", bundlePath.toString()));

        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result);
        assertThat(json.length())
                .as("export_snapshot response must fit within maxResponseSize=262144")
                .isLessThanOrEqualTo(262_144);
    }
}
