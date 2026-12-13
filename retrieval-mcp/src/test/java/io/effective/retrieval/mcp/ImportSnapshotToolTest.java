package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.ImportSnapshotTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T032b (Feature 094, Phase 6, X): {@link ImportSnapshotTool} — tool invocation delegates to
 * {@link McpRetrievalFacade}, is bounded with {@code maxResponseSize == 262_144} (D-3), and
 * returns coded-diagnostic failure envelopes (no raw exceptions).
 */
class ImportSnapshotToolTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    // -----------------------------------------------------------------------
    // Descriptor shape
    // -----------------------------------------------------------------------

    @Test
    void descriptorHasBoundedMaxResponseSizeAndCanonicalSchemaRef() {
        ImportSnapshotTool tool = new ImportSnapshotTool(new McpRetrievalFacade(new RetrievalService()));
        PluginToolDescriptor descriptor = tool.descriptor();

        assertThat(descriptor.name()).isEqualTo("import_snapshot");
        assertThat(descriptor.maxResponseSize()).isEqualTo(262_144); // D-3
        // Feature 176: import_snapshot is merged into manage_snapshot.
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/manage_snapshot.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/manage_snapshot.schema.json");
    }

    @Test
    void schemaResourceExistsAndContainsSnapshotPath() throws Exception {
        var stream = ImportSnapshotTool.class.getClassLoader()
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
    void importSnapshotToolDelegatesToFacadeAndReturnsBoundedPayload() throws Exception {
        // Export from sourceProject, then invoke the tool to import into targetProject.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);
        String sourceGen = sourceSvc.loadStoredIndex(sourceProject).artifactGenerationId();

        Path bundlePath = bundleDir.resolve("tool-import.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "ph");

        RetrievalService targetSvc = factory.create(targetProject);
        McpRetrievalFacade facade = new McpRetrievalFacade(targetSvc);
        ImportSnapshotTool tool = new ImportSnapshotTool(facade);

        Map<String, Object> result = tool.handle(Map.of(
                "bundlePath", bundlePath.toString(),
                "overwrite", true));

        assertThat(result).isNotNull();
        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(result.get("freshness")).isEqualTo("FRESH");
        assertThat(result.get("generationId")).isEqualTo(sourceGen);
    }

    @Test
    void importSnapshotToolEmitsImportedDiagnosticOnSuccess() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        Path bundlePath = bundleDir.resolve("diag-import.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "ph");

        RetrievalService targetSvc = factory.create(targetProject);
        McpRetrievalFacade facade = new McpRetrievalFacade(targetSvc);
        ImportSnapshotTool tool = new ImportSnapshotTool(facade);

        Map<String, Object> result = tool.handle(Map.of(
                "bundlePath", bundlePath.toString(),
                "overwrite", true));

        @SuppressWarnings("unchecked")
        List<String> diagnosticCodes = (List<String>) result.get("diagnosticCodes");
        assertThat(diagnosticCodes).as("must carry snapshot.imported diagnostic code")
                .contains(SnapshotDiagnosticCodes.IMPORTED);
    }

    @Test
    void importSnapshotToolRefusalWithoutOverwriteReturnsCodedDiagnostic() throws Exception {
        // Export source, index target (non-empty workspace), import without overwrite → refusal.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);
        RetrievalService targetSvc = factory.create(targetProject);
        targetSvc.indexProject(targetProject);

        Path bundlePath = bundleDir.resolve("refusal-import.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "ph");

        McpRetrievalFacade facade = new McpRetrievalFacade(targetSvc);
        ImportSnapshotTool tool = new ImportSnapshotTool(facade);

        Map<String, Object> result = tool.handle(Map.of(
                "bundlePath", bundlePath.toString(),
                "overwrite", false)); // no overwrite

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(result.containsKey("diagnostics") || result.containsKey("diagnosticCodes")).isTrue();
    }

    @Test
    void importSnapshotToolReturnsCodedDiagnosticFailureEnvelopeNotRawException() {
        // No coordinator → must return coded failure, not throw.
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        ImportSnapshotTool tool = new ImportSnapshotTool(facade);

        Map<String, Object> result = tool.handle(Map.of(
                "bundlePath", "/tmp/does-not-exist.bundle",
                "overwrite", true));

        assertThat(result).isNotNull();
        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(result.containsKey("diagnostics")).isTrue();
    }

    @Test
    void importSnapshotToolMissingBundlePathReturnsUsageError() {
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        ImportSnapshotTool tool = new ImportSnapshotTool(facade);

        // Missing required bundlePath — must return a bounded error
        Map<String, Object> result = tool.handle(Map.of());

        assertThat(result).isNotNull();
        assertThat(result.get("ok")).isEqualTo(false);
    }

    @Test
    void importSnapshotToolResponseFitsWithinMaxResponseSize() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        RetrievalService sourceSvc = factory.create(sourceProject);
        sourceSvc.indexProject(sourceProject);

        Path bundlePath = bundleDir.resolve("bounded-import.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), bundlePath, "ph");

        RetrievalService targetSvc = factory.create(targetProject);
        McpRetrievalFacade facade = new McpRetrievalFacade(targetSvc);
        ImportSnapshotTool tool = new ImportSnapshotTool(facade);

        Map<String, Object> result = tool.handle(Map.of(
                "bundlePath", bundlePath.toString(),
                "overwrite", true));

        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result);
        assertThat(json.length())
                .as("import_snapshot response must fit within maxResponseSize=262144")
                .isLessThanOrEqualTo(262_144);
    }
}
