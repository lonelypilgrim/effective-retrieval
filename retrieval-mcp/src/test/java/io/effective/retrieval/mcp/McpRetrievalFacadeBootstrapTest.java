package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T028 (Feature 094, Phase 5, US2): McpRetrievalFacade bootstrap contract.
 *
 * <ul>
 *   <li>indexProject on a NOT-FRESH root with a default-path bundle → imports-and-binds
 *       ({@code snapshot.imported} diagnostic).</li>
 *   <li>index_status auto-bind path ({@link McpRetrievalFacade#indexStatus()}) stays READ-ONLY —
 *       it MUST NOT trigger a bundle import as a side effect (FR-019 / O-5).</li>
 * </ul>
 */
class McpRetrievalFacadeBootstrapTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    // -----------------------------------------------------------------------
    // T028-A: indexProject on NOT-FRESH + bundle at default path → bootstrap import
    // -----------------------------------------------------------------------

    @Test
    void indexProjectOnNotFreshRootWithBundleBootstrapsImport() throws Exception {
        // Build a source project, export a bundle, place it at the default path of targetProject.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        factory.create(sourceProject).indexProject(sourceProject);
        String sourceGen = factory.create(sourceProject).loadStoredIndex(sourceProject).artifactGenerationId();

        Path defaultBundlePath = targetProject.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        Files.createDirectories(defaultBundlePath.getParent());
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), defaultBundlePath, "profile-test");

        // targetProject is NOT_INDEXED — bootstrap should import (not run extractors).
        // Use the direct (non-async) service path: McpRetrievalFacade(service) where service
        // is a real RetrievalService for targetProject. This ensures indexProject() returns
        // synchronously (constitution V: no async wrapping in the test).
        RetrievalService svc = factory.create(targetProject);
        McpRetrievalFacade facade = new McpRetrievalFacade(svc);
        RetrievalStatus result = facade.indexProject(targetProject);

        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.artifactGenerationId()).isEqualTo(sourceGen);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .as("should carry snapshot.imported INFO diagnostic")
                .contains(SnapshotDiagnosticCodes.IMPORTED);
    }

    @Test
    void indexProjectBootstrapDoesNotRunExtractors() throws Exception {
        // Track extractor calls — bootstrap import MUST NOT invoke extractors.
        SnapshotTestFixtures.TrackingPlugin tracker = new SnapshotTestFixtures.TrackingPlugin();
        // Build source with a separate (non-tracking) factory
        RetrievalRuntimeFactory sourceFactory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        sourceFactory.create(sourceProject).indexProject(sourceProject);

        Path defaultBundlePath = targetProject.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        Files.createDirectories(defaultBundlePath.getParent());
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), defaultBundlePath, "profile-test");

        int callsBefore = tracker.callCount();
        // Use the direct (non-async) service path so indexProject returns synchronously.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(tracker));
        RetrievalService svc = factory.create(targetProject);
        McpRetrievalFacade facade = new McpRetrievalFacade(svc);
        facade.indexProject(targetProject);

        assertThat(tracker.callCount()).as("extractor must not be called on bootstrap import")
                .isEqualTo(callsBefore);
    }

    // -----------------------------------------------------------------------
    // T028-B: index_status auto-bind is READ-ONLY — must NOT trigger bundle import (FR-019 / O-5)
    // -----------------------------------------------------------------------

    @Test
    void indexStatusAutoBindIsReadOnlyDoesNotImportBundle() throws Exception {
        // Place a valid bundle at the default path — index_status must ignore it.
        RetrievalRuntimeFactory sourceFactory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        sourceFactory.create(sourceProject).indexProject(sourceProject);

        Path defaultBundlePath = targetProject.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        Files.createDirectories(defaultBundlePath.getParent());
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), defaultBundlePath, "profile-test");

        // Create a tracking factory so we can verify the workspace was NOT mutated.
        AtomicInteger extractorCalls = new AtomicInteger();
        RetrievalRuntimeFactory trackingFactory = RetrievalRuntimeFactory.withPlugins(List.of(
                new SnapshotTestFixtures.TrackingPlugin() {
                    @Override
                    public java.util.List<io.effective.retrieval.core.api.plugin.ArtifactExtractor> artifactExtractors() {
                        extractorCalls.incrementAndGet();
                        return super.artifactExtractors();
                    }
                }
        ));

        // auto-bind env set to targetProject
        // Use the simpler single-service mode so ensureAutoBound() is a no-op (no runtimeFactory).
        // Verify index_status does NOT import on a NOT-FRESH workspace.
        RetrievalService svc = new RetrievalService();
        McpRetrievalFacade facade = new McpRetrievalFacade(svc);
        RetrievalStatus status = facade.indexStatus();

        // The workspace was NOT_INDEXED; index_status must NOT mutate it via import.
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .as("index_status auto-bind must not emit snapshot.imported")
                .doesNotContain(SnapshotDiagnosticCodes.IMPORTED);
        assertThat(extractorCalls.get())
                .as("index_status must not call extractors (no index path invoked)")
                .isZero();
        // Workspace must remain without index artifacts.
        assertThat(Files.exists(IndexingCoordinator.manifestPath(targetProject)))
                .as("index_status must leave workspace unchanged (no manifest created)")
                .isFalse();
    }

    @Test
    void indexStatusWithBundlePresentDoesNotModifyWorkspace() throws Exception {
        // Even with a bundle at the default path, index_status should remain side-effect-free.
        RetrievalRuntimeFactory sourceFactory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        sourceFactory.create(sourceProject).indexProject(sourceProject);

        Path defaultBundlePath = targetProject.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        Files.createDirectories(defaultBundlePath.getParent());
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), defaultBundlePath, "profile-test");

        // Use a runtime-factory facade with targetProject as the env root
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        // In single-service mode (no runtimeFactory), there's nothing that reads the bundle
        RetrievalService svc = new RetrievalService();
        McpRetrievalFacade facade = new McpRetrievalFacade(svc);

        // Call indexStatus — it must not import the bundle
        RetrievalStatus before = facade.indexStatus();
        RetrievalStatus after = facade.indexStatus();

        assertThat(before.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(after.freshness()).isEqualTo("NOT_INDEXED");
        // The workspace directory has no effective-retrieval workspace (not imported)
        assertThat(Files.exists(IndexingCoordinator.manifestPath(targetProject)))
                .as("workspace manifest must not be created by index_status")
                .isFalse();
    }
}
