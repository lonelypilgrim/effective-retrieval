package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class McpStoredIndexRestartTest {
    @TempDir
    Path projectRoot;

    @Test
    void projectRootStatusAfterRestartInspectsStoredStateWithoutBindingRetrievalProject() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway firstGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap first = indexProject(firstGateway, projectRoot);
        McpEntrypointFixture.StatusMap completed = awaitSucceeded(firstGateway, projectRoot, first.jobId());
        McpToolGateway restartedGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap status = indexStatus(restartedGateway, projectRoot);
        Map<String, Object> searchBeforeBind = search(restartedGateway);

        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.artifactGenerationId()).isEqualTo(completed.artifactGenerationId());
        assertThat(searchBeforeBind.get("generationId")).isEqualTo("not-indexed");
        assertThat(searchArtifactIds(searchBeforeBind)).isEmpty();
    }

    @Test
    void indexProjectAfterRestartReusesStoredIndexAndBindsSearchAndGet() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway firstGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap first = indexProject(firstGateway, projectRoot);
        McpEntrypointFixture.StatusMap completed = awaitSucceeded(firstGateway, projectRoot, first.jobId());
        McpToolGateway restartedGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        @SuppressWarnings("unchecked")
        McpEntrypointFixture.StatusMap reused = new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) restartedGateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", projectRoot.toString())));
        Map<String, Object> searchResult = search(restartedGateway);
        // 130 US2: the get_artifact JSON gateway path now returns the compact Map envelope.
        @SuppressWarnings("unchecked")
        Map<String, Object> artifact = (Map<String, Object>) restartedGateway.invoke("get_artifact",
                Map.of("artifactId", "java.class:module-a.SyntheticService"));
        // 130 US2: the impact JSON gateway path now returns the compact Map payload (like search).
        @SuppressWarnings("unchecked")
        Map<String, Object> impact = (Map<String, Object>) restartedGateway.invoke("impact",
                Map.of("artifactId", "java.class:module-a.SyntheticService"));

        assertThat(reused.state()).isEqualTo("REUSED");
        assertThat(reused.artifactGenerationId()).isEqualTo(completed.artifactGenerationId());
        assertThat(searchArtifactIds(searchResult))
                .containsExactly("java.class:module-a.SyntheticService");
        assertThat(((Map<?, ?>) artifact.get("result")).get("id")).isEqualTo("java.class:module-a.SyntheticService");
        assertThat(impact.get("freshnessState")).isEqualTo(GenerationFreshnessState.CURRENT.name());
        assertThat(impact.get("originArtifactId")).isEqualTo("java.class:module-a.SyntheticService");
        // Feature 358: releases THIS gateway's reindex, which is the submit site here. An earlier
        // version of this comment said it covered the FIRST gateway's writer -- that was wrong and
        // self-contradictory, since awaiting a successor cannot wait on a predecessor. The first
        // gateway's job is already awaited by awaitSucceeded(firstGateway, ...) above; this call
        // covers the restarted gateway's own reindex, whose REUSED verdict is not statically
        // guaranteed.
        AsyncIndexReleaseFixture.awaitTerminal(restartedGateway, projectRoot);
    }

    @Test
    void noArgumentStatusWithoutActiveProjectReportsNotIndexedDiagnostic() throws Exception {
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())), true);

        @SuppressWarnings("unchecked")
        McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "verbose", true)));

        assertThat(status.state()).isEqualTo("NOT_INDEXED");
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).extracting(d -> d.get("code")).containsExactly("index.not_indexed");
    }

    @Test
    void projectRootAliasStatusAfterRestartReportsStoredState() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway firstGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap first = indexProject(firstGateway, projectRoot);
        McpEntrypointFixture.StatusMap completed = awaitSucceeded(firstGateway, projectRoot, first.jobId());
        McpToolGateway restartedGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        @SuppressWarnings("unchecked")
        McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) restartedGateway.invoke("manage_project_index", Map.of("action", "inspect", "projectRoot", projectRoot.toString())));

        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.artifactGenerationId()).isEqualTo(completed.artifactGenerationId());
    }

    @Test
    void partialStoredIndexAfterRestartIsReportedAndOrdinaryRequestRebuilds() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway firstGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap first = indexProject(firstGateway, projectRoot);
        var prior = awaitSucceeded(firstGateway, projectRoot, first.jobId());
        Files.delete(IndexingCoordinator.graphSnapshotPath(projectRoot));
        McpToolGateway restartedGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        var damaged = indexStatus(restartedGateway, projectRoot);
        assertThat(damaged.state()).isEqualTo("INCOMPATIBLE");
        assertThat(damaged.freshness()).isEqualTo("PARTIAL");
        assertThat(damaged.diagnostics()).extracting(d -> d.get("code")).containsExactly("index.partial_index");

        var accepted = indexProject(restartedGateway, projectRoot);
        assertThat(accepted.state()).isIn("RUNNING", "ACCEPTED");
        var recovered = awaitSucceeded(restartedGateway, projectRoot, accepted.jobId());
        assertThat(recovered.artifactGenerationId()).isNotEqualTo(prior.artifactGenerationId());
        assertThat(recovered.graphGenerationId()).isEqualTo(recovered.artifactGenerationId());
    }

    @Test
    void corruptStoredIndexAfterRestartIsReportedAndOrdinaryRequestRebuilds() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway firstGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);
        McpEntrypointFixture.StatusMap first = indexProject(firstGateway, projectRoot);
        var prior = awaitSucceeded(firstGateway, projectRoot, first.jobId());
        // Per spec FR-007 and contracts/contract-changes.md sub-item 3a, the lightweight
        // verifyGraphSnapshotReadable check uses the first byte: '{' passes, anything else
        // is flagged as INCOMPATIBLE. The fixture content therefore must NOT start with '{'
        // so the new check produces a deterministic INCOMPATIBLE diagnostic.
        Files.writeString(IndexingCoordinator.graphSnapshotPath(projectRoot), "NOT-JSON-CONTENT");
        McpToolGateway restartedGateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        var damaged = indexStatus(restartedGateway, projectRoot);
        assertThat(damaged.state()).isEqualTo("INCOMPATIBLE");
        assertThat(damaged.freshness()).isEqualTo("INCOMPATIBLE");
        assertThat(damaged.diagnostics()).extracting(d -> d.get("code")).containsExactly("index.incompatible_index");

        var accepted = indexProject(restartedGateway, projectRoot);
        assertThat(accepted.state()).isIn("RUNNING", "ACCEPTED");
        var recovered = awaitSucceeded(restartedGateway, projectRoot, accepted.jobId());
        assertThat(recovered.artifactGenerationId()).isNotEqualTo(prior.artifactGenerationId());
        assertThat(recovered.graphGenerationId()).isEqualTo(recovered.artifactGenerationId());
    }

    @Test
    void repeatedIndexStatusForSameRootReturnsConsistentSucceededPayloads() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexProject(gateway, projectRoot);
        McpEntrypointFixture.StatusMap succeeded = awaitSucceeded(gateway, projectRoot, first.jobId());

        List<McpEntrypointFixture.StatusMap> results = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            results.add(indexStatus(gateway, projectRoot));
        }

        for (McpEntrypointFixture.StatusMap result : results) {
            assertThat(result.state()).isEqualTo("SUCCEEDED");
            assertThat(result.freshness()).isEqualTo("FRESH");
            assertThat(result.artifactGenerationId()).isEqualTo(succeeded.artifactGenerationId());
        }
    }

    @Test
    void concurrentIndexStatusForSameRootProducesConsistentPayloads() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(factory, true);

        McpEntrypointFixture.StatusMap first = indexProject(gateway, projectRoot);
        awaitSucceeded(gateway, projectRoot, first.jobId());

        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<McpEntrypointFixture.StatusMap>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                startGate.await();
                return indexStatus(gateway, projectRoot);
            }));
        }
        startGate.countDown();
        pool.shutdown();
        pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS);

        List<McpEntrypointFixture.StatusMap> results = new ArrayList<>();
        for (Future<McpEntrypointFixture.StatusMap> future : futures) {
            results.add(future.get());
        }

        String expectedState = results.get(0).state();
        String expectedFreshness = results.get(0).freshness();
        String expectedGenerationId = results.get(0).artifactGenerationId();
        for (McpEntrypointFixture.StatusMap result : results) {
            assertThat(result.state()).isEqualTo(expectedState);
            assertThat(result.freshness()).isEqualTo(expectedFreshness);
            assertThat(result.artifactGenerationId()).isEqualTo(expectedGenerationId);
        }
    }

    // 083 (Gate-2 C1): the registered search_artifacts JSON handler now returns the shared toPayload Map
    // for BOTH projections (no more raw AgentNavigationResponse for FULL), so read the Map shape here.
    @SuppressWarnings("unchecked")
    private Map<String, Object> search(McpToolGateway gateway) {
        return (Map<String, Object>) gateway.invoke("search_artifacts",
                Map.of("query", "SyntheticService", "maxResults", 5));
    }

    @SuppressWarnings("unchecked")
    private static List<String> searchArtifactIds(Map<String, Object> searchPayload) {
        List<Map<String, Object>> data = (List<Map<String, Object>>) searchPayload.get("data");
        return data.stream().map(entry -> (String) entry.get("id")).toList();
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap indexProject(McpToolGateway gateway, Path root) {
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", root.toString())));
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap indexStatus(McpToolGateway gateway, Path root) {
        // Feature 134: these restart assertions read diagnostic OBJECTS → verbose.
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "projectRoot", root.toString(), "verbose", true)));
    }

    private McpEntrypointFixture.StatusMap awaitSucceeded(McpToolGateway gateway, Path root,
            String jobId) throws Exception {
        AwaitUntil.awaitUntil(
                () -> "SUCCEEDED".equals(indexStatus(gateway, root).state()),
                Duration.ofSeconds(5));
        McpEntrypointFixture.StatusMap status = indexStatus(gateway, root);
        assertThat(status.jobId()).isEqualTo(jobId);
        return status;
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>module-a</module>
                  </modules>
                </project>
                """);
        write(root.resolve("module-a/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>jar</packaging>
                </project>
                """);
        write(root.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("restart-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:module-a.SyntheticService",
                    "java.class", "module-a", "SyntheticService", "module-a.SyntheticService",
                    "SyntheticService", "SyntheticService", "module-a/src/main/java/SyntheticService.java:L1-L1",
                    Map.of(), "restart-fixture", "fixture-generation", List.of(new Evidence("restart-fixture",
                    "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService",
                    "fixture", Confidence.EXACT)))));
        }
    }

}
