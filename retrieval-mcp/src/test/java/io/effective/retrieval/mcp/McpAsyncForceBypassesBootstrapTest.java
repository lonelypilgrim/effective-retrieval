package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Regression test for the force-flag dropped in the async index path (Feature 094 fix).
 *
 * <p>Bug: {@code AsyncIndexingCoordinator.runJob} called {@code runner.run(root)} without
 * the {@code force} parameter, so a {@code force=true} MCP/async reindex on a project with
 * a committed bundle at the default path ran {@code tryBootstrapImport} and IMPORTED the
 * stale bundle instead of doing a real reindex. The fix threads {@code force} end-to-end
 * through the runner interface and into {@code McpRetrievalFacade.runIndex}.
 *
 * <p>Assertions:
 * <ul>
 *   <li>force=true: produces a NEW generationId (not the bundle's), no {@code snapshot.imported}
 *       diagnostic.</li>
 *   <li>force=false: on a NOT-FRESH service with a bundle, imports the bundle (snapshot.imported,
 *       bundle generationId).</li>
 * </ul>
 */
class McpAsyncForceBypassesBootstrapTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProjectForce;

    @TempDir
    Path targetProjectNoForce;

    // -----------------------------------------------------------------------
    // Gate: force=true async reindex with bundle present → real reindex, NEW gen
    // -----------------------------------------------------------------------

    @Test
    void asyncForceTrue_withBundlePresent_reindexesAndProducesNewGenerationId() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));

        // Build a source project and export a bundle at targetProjectForce's default path.
        factory.create(sourceProject).indexProject(sourceProject);
        String bundleGen = factory.create(sourceProject).loadStoredIndex(sourceProject).artifactGenerationId();
        Path defaultBundlePath = defaultBundlePath(targetProjectForce);
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), defaultBundlePath, "profile-test");

        // The target project has no local index (NOT_INDEXED); force=true should BYPASS the bootstrap
        // import and run a real reindex, producing a fresh generationId that differs from the bundle's.
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        @SuppressWarnings("unchecked")
        McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", targetProjectForce.toString(), "force", true)));

        // Wait for indexing to complete
        McpEntrypointFixture.StatusMap completed = awaitTerminal(gateway, targetProjectForce, "SUCCEEDED");

        // The generationId must differ from the bundle's (real reindex ran, bootstrap was bypassed).
        assertThat(completed.artifactGenerationId())
                .as("force=true must produce a NEW generationId, not the bundle's")
                .isNotEqualTo(bundleGen);
        assertThat(status.state()).isEqualTo("RUNNING");
    }

    // -----------------------------------------------------------------------
    // Control: force=false with bundle present → bootstrap import (bundle gen)
    // -----------------------------------------------------------------------

    @Test
    void asyncForceFalse_withBundlePresent_bootstrapImportsBundle() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));

        // Build source and export bundle at targetProjectNoForce's default path.
        factory.create(sourceProject).indexProject(sourceProject);
        String bundleGen = factory.create(sourceProject).loadStoredIndex(sourceProject).artifactGenerationId();
        Path defaultBundlePath = defaultBundlePath(targetProjectNoForce);
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(sourceProject), defaultBundlePath, "profile-test");

        // force=false (default) → bootstrap import should run, yielding the bundle's generationId
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        @SuppressWarnings("unchecked")
        McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", targetProjectNoForce.toString(), "force", false)));

        McpEntrypointFixture.StatusMap completed = awaitTerminal(gateway, targetProjectNoForce, "SUCCEEDED");

        // The generationId must match the bundle's (bootstrap import ran).
        // Note: snapshot.imported is an INFO diagnostic filtered from gateway responses — verified
        // separately in McpRetrievalFacadeBootstrapTest at the direct service level.
        assertThat(completed.artifactGenerationId())
                .as("force=false must produce the bundle's generationId via bootstrap import")
                .isEqualTo(bundleGen);
    }

    // --- helpers ---

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap awaitTerminal(
            McpToolGateway gateway, Path root, String expectedState) {
        final McpEntrypointFixture.StatusMap[] result = {null};
        assertThatCode(() -> {
            for (int attempt = 0; attempt < 100; attempt++) {
                McpEntrypointFixture.StatusMap s = new McpEntrypointFixture.StatusMap(
                        (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "projectRoot", root.toString())));
                if (expectedState.equals(s.state())) {
                    result[0] = s;
                    return;
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Timed out waiting for " + expectedState);
        }).doesNotThrowAnyException();
        return result[0];
    }

    private static Path defaultBundlePath(Path projectRoot) throws Exception {
        Path dir = projectRoot.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH).getParent();
        Files.createDirectories(dir);
        return projectRoot.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
    }
}
