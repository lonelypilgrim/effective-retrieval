package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class McpAsyncRetrievalDuringIndexingTest {
    @TempDir
    Path projectRoot;

    @Test
    void searchDuringFirstRunningIndexReturnsBoundedIndexingDiagnostic() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);

        McpEntrypointFixture.StatusMap status = index(gateway, projectRoot, false);
        assertThat(status.state()).isEqualTo("RUNNING");
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        SearchView search = search(gateway);

        assertThat(search.generationId()).isEqualTo("not-indexed");
        assertThat(search.artifactIds()).isEmpty();
        assertThat(search.diagnostics()).containsExactly("index.indexing_in_progress");
        plugin.release();
        awaitTerminal(gateway, projectRoot, status.jobId());
    }

    @Test
    void searchDuringForcedReindexUsesLastCompletedGenerationWithIndexingDiagnostic() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);

        McpEntrypointFixture.StatusMap first = index(gateway, projectRoot, false);
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        plugin.release();
        McpEntrypointFixture.StatusMap completed = awaitTerminal(gateway, projectRoot, first.jobId());
        plugin.blockNextRun();

        McpEntrypointFixture.StatusMap reindexing = index(gateway, projectRoot, true);
        assertThat(reindexing.state()).isEqualTo("RUNNING");
        assertThat(plugin.awaitStartedCount(2)).isGreaterThanOrEqualTo(2);
        SearchView search = search(gateway);

        assertThat(search.generationId()).isEqualTo(completed.artifactGenerationId());
        assertThat(search.artifactIds()).containsExactly("java.class:module-a.SyntheticService");
        // Feature 314 (ROADMAP #105): with graphExpand now default-ON, expansion RUNS on this request
        // and honestly reports that it produced nothing against the last-completed generation. The
        // added code is the expansion's own honesty signal, not a new failure — the served rows and
        // the served generation are unchanged, and `index.indexing_in_progress` is still emitted.
        //
        // Feature 319 (ROADMAP #85) adds `subject_seed.applied` for the same reason one layer up: the
        // query names a subject, subject seeding is now default-ON, and it resolved. What this test is
        // ABOUT is unchanged and is still asserted exactly — the served row, the served generation, and
        // `index.indexing_in_progress` during a forced reindex. The assertion stays `containsExactly`
        // rather than `contains` precisely so a future control cannot slip an unnoticed code onto the
        // during-indexing envelope.
        assertThat(search.diagnostics())
                .containsExactlyInAnyOrder("search.graph_expansion_empty", "subject_seed.applied",
                        // Feature 364 adds NOTHING here, and that is the point of its emission gate:
                        // expansion ran but produced no appendix row, so the window could not have
                        // affected this page and says nothing about it. An interim version of that
                        // feature did add `appendix_window.applied` to this envelope; the fresh-Opus
                        // final review objected that a hint riding every default-path response is an
                        // unreviewed change for every existing consumer, and it was right.
                        //
                        // Feature 483 Stage 2 DOES add a code, and it is the reviewed change 364 lacked:
                        // 482 FR-008 requires an absent subjectAnchor to serve exactly what explicit true
                        // serves, and explicit true reports its outcome on every page. Here the step did
                        // not apply, so the page and its rows are unchanged; the GO measurement included
                        // this envelope.
                        "subject_anchor.not_applied",
                        "index.indexing_in_progress");
        plugin.release();
        awaitTerminal(gateway, projectRoot, reindexing.jobId());
    }

    @Test
    void searchDuringRestartedForcedReindexLoadsLastCompletedGenerationWithIndexingDiagnostic() throws Exception {
        BlockingPlugin firstPlugin = new BlockingPlugin();
        writeProject(projectRoot);
        RetrievalRuntimeFactory firstFactory = RetrievalRuntimeFactory.withPlugins(List.of(firstPlugin));
        McpToolGateway firstGateway = McpServerMain.gatewayWithRuntimeFactory(firstFactory, true);
        McpEntrypointFixture.StatusMap first = index(firstGateway, projectRoot, false);
        assertThat(firstPlugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        firstPlugin.release();
        McpEntrypointFixture.StatusMap completed = awaitTerminal(firstGateway, projectRoot, first.jobId());

        BlockingPlugin restartedPlugin = new BlockingPlugin();
        McpToolGateway restartedGateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(restartedPlugin)), true);
        McpEntrypointFixture.StatusMap reindexing = index(restartedGateway, projectRoot, true);
        assertThat(reindexing.state()).isEqualTo("RUNNING");
        assertThat(restartedPlugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);

        SearchView search = search(restartedGateway);

        assertThat(search.generationId()).isEqualTo(completed.artifactGenerationId());
        assertThat(search.artifactIds()).containsExactly("java.class:module-a.SyntheticService");
        // Feature 314 (ROADMAP #105): with graphExpand now default-ON, expansion RUNS on this request
        // and honestly reports that it produced nothing against the last-completed generation. The
        // added code is the expansion's own honesty signal, not a new failure — the served rows and
        // the served generation are unchanged, and `index.indexing_in_progress` is still emitted.
        //
        // Feature 319 (ROADMAP #85) adds `subject_seed.applied` for the same reason one layer up: the
        // query names a subject, subject seeding is now default-ON, and it resolved. What this test is
        // ABOUT is unchanged and is still asserted exactly — the served row, the served generation, and
        // `index.indexing_in_progress` during a forced reindex. The assertion stays `containsExactly`
        // rather than `contains` precisely so a future control cannot slip an unnoticed code onto the
        // during-indexing envelope.
        assertThat(search.diagnostics())
                .containsExactlyInAnyOrder("search.graph_expansion_empty", "subject_seed.applied",
                        // Feature 364 adds NOTHING here, and that is the point of its emission gate:
                        // expansion ran but produced no appendix row, so the window could not have
                        // affected this page and says nothing about it. An interim version of that
                        // feature did add `appendix_window.applied` to this envelope; the fresh-Opus
                        // final review objected that a hint riding every default-path response is an
                        // unreviewed change for every existing consumer, and it was right.
                        //
                        // Feature 483 Stage 2 DOES add a code, and it is the reviewed change 364 lacked:
                        // 482 FR-008 requires an absent subjectAnchor to serve exactly what explicit true
                        // serves, and explicit true reports its outcome on every page. Here the step did
                        // not apply, so the page and its rows are unchanged; the GO measurement included
                        // this envelope.
                        "subject_anchor.not_applied",
                        "index.indexing_in_progress");
        restartedPlugin.release();
        awaitTerminal(restartedGateway, projectRoot, reindexing.jobId());
    }

    @Test
    void boundRetrievalToolsUseLastCompletedGenerationWithIndexingDiagnosticDuringForcedReindex() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);
        McpEntrypointFixture.StatusMap first = index(gateway, projectRoot, false);
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        plugin.release();
        McpEntrypointFixture.StatusMap completed = awaitTerminal(gateway, projectRoot, first.jobId());
        plugin.blockNextRun();

        McpEntrypointFixture.StatusMap reindexing = index(gateway, projectRoot, true);
        assertThat(plugin.awaitStartedCount(2)).isGreaterThanOrEqualTo(2);
        // 130 US2: the get_artifact JSON gateway path now returns the compact Map envelope.
        @SuppressWarnings("unchecked")
        Map<String, Object> artifact = (Map<String, Object>) gateway.invoke("get_artifact",
                Map.of("artifactId", "java.class:module-a.SyntheticService"));
        Map<?, ?> trace = (Map<?, ?>) gateway.invoke("traverse", Map.of("fromArtifactId",
                "java.class:module-a.SyntheticService", "toArtifactId",
                "java.class:module-a.SyntheticRepository"));
        @SuppressWarnings("unchecked")
        Map<String, Object> impact = (Map<String, Object>) gateway.invoke("impact",
                Map.of("artifactId", "java.class:module-a.SyntheticService"));
        @SuppressWarnings("unchecked")
        Map<String, Object> flow = (Map<String, Object>) gateway.invoke("explain_related",
                Map.of("from", "java.class:module-a.SyntheticService"));

        assertThat(reindexing.state()).isEqualTo("RUNNING");
        assertThat(((Map<?, ?>) artifact.get("generation")).get("artifactGenerationId"))
                .isEqualTo(completed.artifactGenerationId());
        assertThat(((Map<?, ?>) artifact.get("result")).get("id")).isEqualTo("java.class:module-a.SyntheticService");
        assertThat((java.util.List<?>) artifact.get("diagnostics")).extracting("code")
                .containsExactly("index.indexing_in_progress");
        assertThat(trace.get("freshness")).isEqualTo("FRESH");
        assertThat(traceDiagnostics(trace)).contains("index.indexing_in_progress");
        assertThat((java.util.List<?>) impact.get("diagnostics")).extracting("code").contains("index.indexing_in_progress");
        assertThat(flow.get("generationId")).isEqualTo(completed.artifactGenerationId());
        assertThat((java.util.List<?>) flow.get("diagnostics")).extracting("code").contains("index.indexing_in_progress");
        plugin.release();
        awaitTerminal(gateway, projectRoot, reindexing.jobId());
    }

    @Test
    void boundRetrievalToolsReturnBoundedIndexingDiagnosticWhenNoGenerationExists() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);

        McpEntrypointFixture.StatusMap status = index(gateway, projectRoot, false);
        assertThat(status.state()).isEqualTo("RUNNING");
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        // 130 US2: the get_artifact JSON gateway path now returns the compact Map envelope.
        @SuppressWarnings("unchecked")
        Map<String, Object> artifact = (Map<String, Object>) gateway.invoke("get_artifact",
                Map.of("artifactId", "java.class:module-a.SyntheticService"));
        Map<?, ?> trace = (Map<?, ?>) gateway.invoke("traverse", Map.of("fromArtifactId",
                "java.class:module-a.SyntheticService", "toArtifactId",
                "java.class:module-a.SyntheticRepository"));
        @SuppressWarnings("unchecked")
        Map<String, Object> impact = (Map<String, Object>) gateway.invoke("impact",
                Map.of("artifactId", "java.class:module-a.SyntheticService"));
        @SuppressWarnings("unchecked")
        Map<String, Object> flow = (Map<String, Object>) gateway.invoke("explain_related",
                Map.of("from", "java.class:module-a.SyntheticService"));

        // 130 US2: null result ⇒ absent `result` key in the compact envelope (absent ≡ null).
        assertThat(artifact.get("result")).isNull();
        assertThat((java.util.List<?>) artifact.get("diagnostics")).extracting("code")
                .containsExactly("index.indexing_in_progress");
        // 129: get_artifact during first-run indexing (no generation yet) emits a first-class
        // generation.not_indexed error with retryable=TRUE (an indexing job IS in progress) — the only
        // integration coverage of the retryable=true path through the real MCP facade.
        assertThat(artifact.get("error")).isNotNull();
        Map<?, ?> error = (Map<?, ?>) artifact.get("error");
        assertThat(error.get("code")).isEqualTo("generation.not_indexed");
        assertThat(error.get("retryable")).isEqualTo(true);
        assertThat((String) error.get("hint")).isNotBlank();
        assertThat(trace.get("freshness")).isEqualTo("NOT_INDEXED");
        assertThat(traceDiagnostics(trace))
                .containsExactly("retrieval.not_indexed", "index.indexing_in_progress");
        assertThat((java.util.List<?>) impact.get("diagnostics")).extracting("code")
                .containsExactly("impact.not_indexed", "index.indexing_in_progress");
        assertThat((java.util.List<?>) flow.get("diagnostics")).extracting("code")
                .containsExactly("flow.not_indexed", "index.indexing_in_progress");
        plugin.release();
        awaitTerminal(gateway, projectRoot, status.jobId());
    }

    @Test
    void failedForcedBackgroundJobWithholdsUnverifiableGenerationIdsInMcpStatus() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);
        McpEntrypointFixture.StatusMap first = index(gateway, projectRoot, false);
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        plugin.release();
        McpEntrypointFixture.StatusMap completed = awaitTerminal(gateway, projectRoot, first.jobId());
        plugin.blockNextRun();

        McpEntrypointFixture.StatusMap reindexing = index(gateway, projectRoot, true);
        assertThat(plugin.awaitStartedCount(2)).isGreaterThanOrEqualTo(2);
        Files.delete(IndexingCoordinator.graphSnapshotPath(projectRoot));
        Files.createDirectory(IndexingCoordinator.graphSnapshotPath(projectRoot));
        plugin.release();
        McpEntrypointFixture.StatusMap failed = awaitState(gateway, projectRoot, reindexing.jobId(), "FAILED");

        assertThat(completed.artifactGenerationId()).isNotBlank();
        assertThat(failed.artifactGenerationId()).isNull();
        assertThat(failed.graphGenerationId()).isNull();
        assertThat(failed.diagnostics()).extracting(d -> d.get("code"))
                .contains("index.publication_incomplete");
    }

    @Test
    void searchForQueuedProjectReturnsIndexingDiagnosticWithoutStartingExtractor() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        Path queuedRoot = Files.createTempDirectory(projectRoot.getParent(), "synthetic-queued-root");
        writeProject(projectRoot);
        writeProject(queuedRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);

        McpEntrypointFixture.StatusMap running = index(gateway, projectRoot, false);
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        McpEntrypointFixture.StatusMap queued = index(gateway, queuedRoot, false);
        SearchView search = search(gateway);

        assertThat(queued.state()).isEqualTo("ACCEPTED");
        assertThat(search.generationId()).isEqualTo("not-indexed");
        assertThat(search.artifactIds()).isEmpty();
        assertThat(search.diagnostics()).containsExactly("index.indexing_in_progress");
        assertThat(plugin.startedCount()).isEqualTo(1);
        plugin.release();
        awaitTerminal(gateway, projectRoot, running.jobId());
        plugin.release();
        awaitTerminal(gateway, queuedRoot, queued.jobId());
    }

    /**
     * Feature 516 (plan D5, spec amendment A1): a grounding-arm page served during a forced reindex keeps its
     * marker on MCP. The facade's indexing rebuild used to drop {@code queryGrounding}, so MCP lost
     * {@code noExactMatch} while the CLI, which passes the response through, kept it; after 516 the page would
     * also have carried the marked summary with no marker.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aGroundedSearchDuringForcedReindexKeepsItsMarkerAndItsMarkedSummary() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);
        McpEntrypointFixture.StatusMap first = index(gateway, projectRoot, false);
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        plugin.release();
        awaitTerminal(gateway, projectRoot, first.jobId());
        Map<String, Object> idle = (Map<String, Object>) gateway.invoke("search_artifacts",
                Map.of("query", "SyntheticServiceXqz", "maxResults", 5));
        plugin.blockNextRun();
        McpEntrypointFixture.StatusMap reindexing = index(gateway, projectRoot, true);
        assertThat(plugin.awaitStartedCount(2)).isGreaterThanOrEqualTo(2);

        Map<String, Object> during = (Map<String, Object>) gateway.invoke("search_artifacts",
                Map.of("query", "SyntheticServiceXqz", "maxResults", 5));

        assertThat(idle.get("noExactMatch")).as("the idle page is marked by 369's grounding").isEqualTo(true);
        assertThat((List<String>) during.get("diagnostics")).contains("index.indexing_in_progress");
        assertThat(during.get("queryGrounding")).as("the rebuild carries the decision's field")
                .isEqualTo(idle.get("queryGrounding"));
        assertThat(during.get("noExactMatch")).isEqualTo(true);
        assertThat(during.get("summary")).isEqualTo(idle.get("summary"));
        assertThat((String) during.get("summary")).endsWith("; none is named by the request (noExactMatch)");
        assertThat(during.get("responseConfidence")).isEqualTo(idle.get("responseConfidence"));
        assertThat(during.get("data")).isEqualTo(idle.get("data"));
        // The rebuild's recorded pageInfo drop (feature 351) is unchanged.
        assertThat(idle.get("pageInfo")).isNotNull();
        assertThat(during.get("pageInfo")).as("the gateway map carries the dropped pageInfo as null").isNull();
        plugin.release();
        awaitTerminal(gateway, projectRoot, reindexing.jobId());
    }

    // 083 (Gate-2 C1): the registered search_artifacts JSON handler now returns the shared toPayload Map for
    // BOTH projections (no raw AgentNavigationResponse for FULL); SearchView reads the load-bearing fields.
    @SuppressWarnings("unchecked")
    private SearchView search(McpToolGateway gateway) {
        Map<String, Object> payload = (Map<String, Object>) gateway.invoke("search_artifacts",
                Map.of("query", "SyntheticService", "maxResults", 5));
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        List<String> artifactIds = data.stream().map(e -> (String) e.get("id")).toList();
        return new SearchView((String) payload.get("generationId"), artifactIds,
                (List<String>) payload.get("diagnostics"));
    }

    private record SearchView(String generationId, List<String> artifactIds, List<String> diagnostics) {
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap index(McpToolGateway gateway, Path root, boolean force) {
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", root.toString(), "force", force)));
    }

    @SuppressWarnings("unchecked")
    private List<String> traceDiagnostics(Map<?, ?> trace) {
        return (List<String>) trace.get("diagnostics");
    }

    private McpEntrypointFixture.StatusMap awaitTerminal(McpToolGateway gateway, Path root, String jobId) {
        return awaitState(gateway, root, jobId, "SUCCEEDED");
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap awaitState(McpToolGateway gateway, Path root, String jobId,
            String expectedState) {
        AwaitUntil.awaitUntil(
                () -> expectedState.equals(inspectStatus(gateway, root).state()),
                Duration.ofSeconds(5));
        McpEntrypointFixture.StatusMap terminal = inspectStatus(gateway, root);
        assertThat(terminal.jobId()).isEqualTo(jobId);
        return terminal;
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap inspectStatus(McpToolGateway gateway, Path root) {
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index",
                        Map.of("action", "inspect", "projectRoot", root.toString(), "verbose", true)));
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

    private static final class BlockingPlugin implements RetrievalPlugin {
        private final AtomicInteger startedCount = new AtomicInteger();
        private volatile CountDownLatch release = new CountDownLatch(1);

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("blocking-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                startedCount.incrementAndGet();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("synthetic blocking indexer timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return List.of(new Artifact("java.class:module-a.SyntheticService", "java.class", "module-a",
                        "SyntheticService", "module-a.SyntheticService", "SyntheticService",
                        "SyntheticService", "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(),
                        "blocking-fixture", "fixture-generation", List.of(new Evidence("blocking-fixture",
                        "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService",
                        "fixture", Confidence.EXACT))));
            });
        }

        /**
         * Awaits until at least {@code expected} extractor runs have started, then RETURNS
         * the observed started count (await-or-throw via {@link AwaitUntil}); the timeout
         * surfaces as an {@link AwaitUntil.TimeoutException} rather than a silent false.
         * Call sites assert {@code isGreaterThanOrEqualTo(expected)} on the returned count.
         */
        int awaitStartedCount(int expected) {
            AwaitUntil.awaitUntil(() -> startedCount.get() >= expected, Duration.ofSeconds(5));
            return startedCount.get();
        }

        void blockNextRun() {
            release = new CountDownLatch(1);
        }

        void release() {
            release.countDown();
        }

        int startedCount() {
            return startedCount.get();
        }
    }
}
