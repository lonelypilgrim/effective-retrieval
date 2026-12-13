package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 104 US1: {@code index_status} must report the ACTIVE on-disk manifest generation (the same
 * source {@code search}/{@code cluster} read), not the stale in-memory async-job generation. When they
 * diverge after a CLI-style reindex it must surface BOTH via {@code index.generation_mismatch}.
 */
class McpIndexStatusGenerationFreshnessTest {
    @TempDir
    Path projectRoot;

    /** Scenario A (SC-002): async job and on-disk generation agree → active generation, no mismatch. */
    @Test
    void agreeCaseReportsActiveGenerationWithNoMismatchDiagnostic() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexProject(gateway, projectRoot);
        McpEntrypointFixture.StatusMap succeeded = awaitSucceeded(gateway, projectRoot, first.jobId());
        McpEntrypointFixture.StatusMap status = indexStatus(gateway);

        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.artifactGenerationId()).isEqualTo(succeeded.artifactGenerationId());
        assertThat(status.diagnostics()).extracting(d -> d.get("code"))
                .doesNotContain(IndexDiagnosticCodes.GENERATION_MISMATCH);
    }

    /** Scenario B (SC-001): a CLI-style reindex rewrites the on-disk manifest to a NEWER generation. */
    @Test
    void cliReindexMakesStatusReportActiveGenerationAndMismatchDiagnostic() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexProject(gateway, projectRoot);
        McpEntrypointFixture.StatusMap asyncJob = awaitSucceeded(gateway, projectRoot, first.jobId());
        String asyncGeneration = asyncJob.artifactGenerationId();

        // Simulate a CLI reindex: a separate runtime service re-indexes the SAME workspace out-of-band,
        // rewriting .effective-retrieval/index-manifest.json to a fresh generation (G2) without touching
        // the MCP async job store (which still holds G1).
        RetrievalService cliService = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot.toAbsolutePath().normalize());
        String activeGeneration = cliService.indexProject(projectRoot.toAbsolutePath().normalize())
                .artifactGenerationId();
        assertThat(activeGeneration).isNotEqualTo(asyncGeneration);

        McpEntrypointFixture.StatusMap status = indexStatus(gateway);

        assertThat(status.artifactGenerationId()).isEqualTo(activeGeneration);
        assertThat(status.graphGenerationId()).isEqualTo(activeGeneration);
        Map<String, Object> mismatch = status.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.GENERATION_MISMATCH.equals(d.get("code")))
                .findFirst().orElseThrow(() ->
                        new AssertionError("expected an index.generation_mismatch diagnostic: "
                                + status.diagnostics()));
        assertThat(String.valueOf(mismatch.get("severity"))).isEqualTo("WARN");
        // The human-readable message names both generations so the divergence is observable.
        String message = String.valueOf(mismatch.get("message"));
        assertThat(message).contains(activeGeneration).contains(asyncGeneration);
    }

    @Test
    void missingManifestWithReceiptReportsIncompletePublication() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexProject(gateway, projectRoot);
        awaitSucceeded(gateway, projectRoot, first.jobId());
        Files.deleteIfExists(IndexingCoordinator.manifestPath(projectRoot.toAbsolutePath().normalize()));

        McpEntrypointFixture.StatusMap status = indexStatus(gateway);

        assertThat(status.state()).isEqualTo("FAILED");
        assertThat(status.freshness()).isEqualTo("STALE");
        assertThat(status.diagnostics()).extracting(d -> d.get("code"))
                .contains("index.publication_incomplete")
                .doesNotContain(IndexDiagnosticCodes.GENERATION_MISMATCH);
    }

    /** Scenario D (US1.4): projectRoot form reports the active generation + mismatch, binding-free. */
    @Test
    void projectRootFormReportsActiveGenerationWithoutBindingActiveProject() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexProject(gateway, projectRoot);
        McpEntrypointFixture.StatusMap asyncJob = awaitSucceeded(gateway, projectRoot, first.jobId());
        String asyncGeneration = asyncJob.artifactGenerationId();

        RetrievalService cliService = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot.toAbsolutePath().normalize());
        String activeGeneration = cliService.indexProject(projectRoot.toAbsolutePath().normalize())
                .artifactGenerationId();

        McpEntrypointFixture.StatusMap status = indexStatusForRoot(gateway, projectRoot);

        assertThat(status.artifactGenerationId()).isEqualTo(activeGeneration);
        assertThat(status.diagnostics()).extracting(d -> d.get("code"))
                .contains(IndexDiagnosticCodes.GENERATION_MISMATCH);
        // Binding-free: the no-arg active-project search still works against the previously bound
        // project (the projectRoot-form status MUST NOT have rebound or unbound the active service).
        assertThat(searchArtifactIds(gateway))
                .containsExactly("java.class:module-a.SyntheticService");
        assertThat(asyncGeneration).isNotEqualTo(activeGeneration);
    }

    // ---------------------------------------------------------------------------------------------------
    // Feature 120: index_status(projectRoot) NOT_INDEXED → manifest fallback for a CLI-indexed root with
    // NO MCP async job (a fresh MCP server over a project indexed only via the CLI/standalone service).
    // ---------------------------------------------------------------------------------------------------

    /**
     * Feature 120 US1 positive (SC-001): a project indexed ONLY by a standalone (CLI-style)
     * {@link RetrievalService} (NEVER {@code index_project}, so no MCP async job exists for the root) must
     * report {@code SUCCEEDED}/{@code FRESH} with the manifest generation through the path-scoped form —
     * NOT a false {@code NOT_INDEXED}.
     */
    @Test
    void projectRootFormReportsCliIndexedManifestWhenAsyncStateIsNotIndexed() throws Exception {
        writeProject(projectRoot);
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        // Standalone (CLI-style) index: writes the on-disk manifest WITHOUT any MCP async job.
        String manifestGeneration = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(root).indexProject(root).artifactGenerationId();

        // A FRESH MCP gateway: its async coordinator has NEVER seen this root → AsyncIndexState.NOT_INDEXED.
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap status = indexStatusForRoot(gateway, root);

        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.artifactGenerationId()).isEqualTo(manifestGeneration);
        assertThat(status.graphGenerationId()).isEqualTo(manifestGeneration);
        assertThat(status.validationSummary()).isNotNull();
        assertThat(status.diagnostics()).extracting(d -> d.get("code"))
                .doesNotContain("index.not_indexed");
    }

    /** Feature 120 TG3 (I1 · SC-006): the CLI-indexed positive case emits NO index.generation_mismatch. */
    @Test
    void projectRootFormForCliIndexedRootDoesNotEmitGenerationMismatch() throws Exception {
        writeProject(projectRoot);
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())).create(root).indexProject(root);

        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap status = indexStatusForRoot(gateway, root);

        // The OLD NOT_INDEXED path ran reconcileWithActiveGeneration with a null async generation and emitted
        // index.generation_mismatch on top of NOT_INDEXED. The fix routes through the manifest reader, which
        // emits no mismatch when the async generation is null → the diagnostic DISAPPEARS.
        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.diagnostics()).extracting(d -> d.get("code"))
                .doesNotContain(IndexDiagnosticCodes.GENERATION_MISMATCH);
    }

    /**
     * Feature 120 US1 determinism + TG5 (SC-001): two consecutive path-scoped calls return identical
     * state/freshness/generations AND an identical diagnostic code SET.
     */
    @Test
    void projectRootFormIsDeterministicAcrossRepeatedCallsIncludingDiagnosticSet() throws Exception {
        writeProject(projectRoot);
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())).create(root).indexProject(root);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexStatusForRoot(gateway, root);
        McpEntrypointFixture.StatusMap second = indexStatusForRoot(gateway, root);

        assertThat(second.state()).isEqualTo(first.state());
        assertThat(second.freshness()).isEqualTo(first.freshness());
        assertThat(second.artifactGenerationId()).isEqualTo(first.artifactGenerationId());
        assertThat(second.graphGenerationId()).isEqualTo(first.graphGenerationId());
        assertThat(diagnosticCodes(second)).isEqualTo(diagnosticCodes(first));
    }

    /**
     * Feature 120 US1 binding-free (C1 · FR-005 · SC-003): built DIRECTLY via the public
     * {@link McpRetrievalFacade#withRuntimeFactory} (the gateway does not expose its facade), the path-scoped
     * form must leave {@code activeProjectRoot} null BEFORE and AFTER (no production accessor added).
     */
    @Test
    void projectRootFormDoesNotBindActiveProject() throws Exception {
        writeProject(projectRoot);
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())).create(root).indexProject(root);

        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory);
        assertThat(facade.activeProjectRootForTest()).isNull();

        facade.indexStatus(root);

        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    /**
     * Feature 120 US2 negative (SC-002): a root with NO on-disk manifest and no async job must stay
     * {@code NOT_INDEXED} + {@code index.not_indexed} (the fallback never fabricates an index).
     */
    @Test
    void projectRootFormWithNoManifestReportsNotIndexed() throws Exception {
        Path emptyRoot = projectRoot.resolve("empty-no-manifest");
        Files.createDirectories(emptyRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap status = indexStatusForRoot(gateway, emptyRoot.toAbsolutePath().normalize());

        assertThat(status.state()).isEqualTo("NOT_INDEXED");
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).extracting(d -> d.get("code"))
                .contains("index.not_indexed")
                .doesNotContain(IndexDiagnosticCodes.GENERATION_MISMATCH);
    }

    /**
     * Feature 120 TG1 (FR-004/FR-006): a root driven through MCP {@code index_project} to a terminal job and
     * re-submitted within TTL is {@code REUSED}; the path-scoped status must still LOAD + report
     * {@code REUSED}/{@code FRESH} and must NOT be diverted to the NOT_INDEXED manifest branch (which would
     * rewrite the state to SUCCEEDED).
     */
    @Test
    void projectRootFormReusedStillLoadsAndIsNotDivertedToManifestBranch() throws Exception {
        writeProject(projectRoot);
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexProject(gateway, projectRoot);
        awaitSucceeded(gateway, projectRoot, first.jobId());
        // Re-submit the same generation within TTL → REUSED (a fresh terminal job, NOT NOT_INDEXED).
        // async-index-release-exempt: the generation above is still fresh, so this resubmit takes
        // submit()'s freshEnough path and returns REUSED without starting a new indexer. The
        // assertion on resubmit's state pins that; a real job would fail it.
        McpEntrypointFixture.StatusMap resubmit = indexProject(gateway, projectRoot);
        assertThat(resubmit.state()).isEqualTo("REUSED");

        McpEntrypointFixture.StatusMap status = indexStatusForRoot(gateway, root);

        assertThat(status.state()).isEqualTo("REUSED");
        assertThat(status.freshness()).isEqualTo("FRESH");
    }

    /**
     * Feature 120 TG2 (FR-002 edge): a FRESH on-disk manifest that PREDATES the persisted summary fields,
     * with NO async job, must still report {@code SUCCEEDED} via the new branch and carry
     * {@code index.manifest_summary_unavailable}.
     */
    @Test
    void projectRootFormManifestWithoutPersistedSummaryReportsSucceededWithDiagnostic() throws Exception {
        Path root = projectRoot.resolve("legacy-manifest").toAbsolutePath().normalize();
        Files.createDirectories(root);
        // A legacy-style manifest: non-empty pluginStatuses but empty activePlugins, zero linkCount/elapsed,
        // empty linkTypeCounts → ManifestValidationSummaryMapper.lacksPersistedSummary() is true. Feature 174:
        // it DOES carry the current compatibility fingerprint (a fingerprint-less manifest is now
        // MISSING_METADATA → INCOMPATIBLE), so the freshness stays SUCCEEDED + summary-unavailable.
        io.effective.retrieval.core.runtime.index.CompatibilityFingerprint fp =
                io.effective.retrieval.core.runtime.index.CompatibilityFingerprint.current();
        IndexingManifest legacy = new IndexingManifest(
                "legacy-generation-1", 1, Map.of("java.class", 1),
                List.of(new PluginStatus("freshness-fixture", "0.1.0", PluginRunStatus.COMPLETED, 1, 0, List.of())),
                List.of(), List.of(), "2026-06-03T00:00:00Z", Map.of(), Map.of(),
                0, Map.of(), List.of(), 0L, null, Map.of(),
                fp.engineIndexSchemaVersion(), fp.luceneMajorMinor(), fp.producerBuild());
        var search = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        try {
            search.indexFullRebuildToWorkspace(IndexingCoordinator.workspacePath(root), List.of(), legacy.generationId());
        } finally {
            search.close();
        }
        var graph = new io.effective.retrieval.graph.snapshot.GraphSnapshotStore();
        graph.save(IndexingCoordinator.graphSnapshotPath(root),
                graph.build(legacy.generationId(), legacy.generationId(), List.of(), List.of()));
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(root), legacy);

        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap status = indexStatusForRoot(gateway, root);

        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.artifactGenerationId()).isEqualTo("legacy-generation-1");
        assertThat(status.diagnostics()).extracting(d -> d.get("code"))
                .contains(IndexDiagnosticCodes.MANIFEST_SUMMARY_UNAVAILABLE);
    }

    @Test
    void coldDefaultRootInspectDisclosesAnInterruptedPublication() throws Exception {
        writeProject(projectRoot);
        var factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        factory.create(projectRoot).indexProject(projectRoot);
        Files.writeString(IndexingCoordinator.workspacePath(projectRoot).resolve("index-publication.json"),
                "{\"version\":1,\"attemptId\":\"pending\",\"targetGenerationId\":\"next\",\"phase\":\"PENDING\"}");
        var facade = McpRetrievalFacade.withRuntimeFactory(factory);
        facade.setAutoBindEnvForTest(projectRoot::toString);

        var status = facade.indexStatus();

        assertThat(status.freshness()).isEqualTo("STALE");
        assertThat(status.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains("index.publication_incomplete");
        assertThat(facade.activeRoot()).isNull();
    }

    @Test
    void pendingPublicationWithholdsManifestCountersFromTheQualityReport() throws Exception {
        writeProject(projectRoot);
        var factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        var built = factory.create(projectRoot).indexProject(projectRoot);
        var workspace = IndexingCoordinator.workspacePath(projectRoot);
        Files.writeString(workspace.resolve("index-publication.json"),
                "{\"version\":1,\"attemptId\":\"pending\",\"targetGenerationId\":\""
                        + built.artifactGenerationId() + "\",\"phase\":\"PENDING\"}");

        var payload = new io.effective.retrieval.mcp.tools.QualityReportTool().report(projectRoot, "working-tree");
        var resolution = (Map<?, ?>) payload.get("linkResolution");
        assertThat(resolution.get("available")).isEqualTo(false);
        assertThat(resolution.get("unavailableReason")).isEqualTo("publication-incomplete");
        assertThat(resolution.get("generationId")).isNull();
    }

    private Set<String> diagnosticCodes(McpEntrypointFixture.StatusMap status) {
        return status.diagnostics().stream().map(d -> String.valueOf(d.get("code"))).collect(Collectors.toSet());
    }

    // 083 (Gate-2 C1): the registered search_artifacts JSON handler returns the shared toPayload Map for
    // BOTH projections; extract the ordered artifactId list from the Map data entries.
    @SuppressWarnings("unchecked")
    private List<String> searchArtifactIds(McpToolGateway gateway) {
        Map<String, Object> payload = (Map<String, Object>) gateway.invoke("search_artifacts",
                Map.of("query", "SyntheticService", "maxResults", 5));
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        return data.stream().map(e -> (String) e.get("id")).toList();
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap indexProject(McpToolGateway gateway, Path root) {
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", root.toString())));
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap indexStatus(McpToolGateway gateway) {
        // Feature 134: these tests assert diagnostic OBJECTS + validationSummary, which are now behind
        // verbose=true (the concise default emits diagnosticCount + summaryCounts only).
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "verbose", true)));
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap indexStatusForRoot(McpToolGateway gateway, Path root) {
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "projectRoot", root.toString(), "verbose", true)));
    }

    private McpEntrypointFixture.StatusMap awaitSucceeded(McpToolGateway gateway, Path root, String jobId)
            throws Exception {
        AwaitUntil.awaitUntil(
                () -> "SUCCEEDED".equals(indexStatusForRoot(gateway, root).state()),
                Duration.ofSeconds(5));
        McpEntrypointFixture.StatusMap status = indexStatusForRoot(gateway, root);
        assertThat(status.jobId()).isEqualTo(jobId);
        return status;
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("freshness-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:module-a.SyntheticService",
                    "java.class", "module-a", "SyntheticService", "module-a.SyntheticService",
                    "SyntheticService", "SyntheticService", "module-a/src/main/java/SyntheticService.java:L1-L1",
                    Map.of(), "freshness-fixture", "fixture-generation", List.of(new Evidence("freshness-fixture",
                    "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService",
                    "fixture", Confidence.EXACT)))));
        }
    }
}
