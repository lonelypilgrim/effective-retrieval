package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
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

/**
 * Feature 254 (T021) — the MCP facade's diagnostics-only TraverseResult reconstruction
 * ({@code McpRetrievalFacade.traverse} indexing-in-progress rewrite, :824-832) MUST copy {@code whyNot}
 * through. A class-node reverse traverse over the last-completed generation DURING a forced reindex is
 * empty → classified {@code class_node_no_incoming}; the field must survive the indexing-in-progress
 * rewrite (R2 wiring obligation).
 */
class TraverseWhyNotCopyThroughTest {

    @TempDir
    Path projectRoot;

    @Test
    @SuppressWarnings("unchecked")
    void whyNotSurvivesIndexingInProgressDiagnosticReconstruction() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);

        // First index to completion so a generation exists.
        McpEntrypointFixture.StatusMap first = index(gateway, false);
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        plugin.release();
        awaitTerminal(gateway, first.jobId());
        plugin.blockNextRun();

        // Now start a forced reindex → indexing-in-progress; reads use the last-completed generation.
        McpEntrypointFixture.StatusMap reindexing = index(gateway, true);
        assertThat(reindexing.state()).isEqualTo("RUNNING");
        assertThat(plugin.awaitStartedCount(2)).isGreaterThanOrEqualTo(2);

        // Reverse traverse from the class node → empty → class_node_no_incoming, through the rewrite.
        Map<String, Object> trace = (Map<String, Object>) gateway.invoke("traverse", Map.of(
                "fromArtifactId", "java.class:module-a.SyntheticService",
                "direction", "reverse"));

        assertThat((List<String>) trace.get("diagnostics")).contains("index.indexing_in_progress");
        Map<String, Object> whyNot = (Map<String, Object>) trace.get("whyNot");
        assertThat(whyNot).as("whyNot must survive the diagnostics-only reconstruction").isNotNull();
        assertThat(whyNot.get("code")).isEqualTo("class_node_no_incoming");

        plugin.release();
        awaitTerminal(gateway, reindexing.jobId());
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap index(McpToolGateway gateway, boolean force) {
        return new McpEntrypointFixture.StatusMap((Map<String, Object>) gateway.invoke(
                "manage_project_index",
                Map.of("action", "reindex", "projectRoot", projectRoot.toString(), "force", force)));
    }

    private void awaitTerminal(McpToolGateway gateway, String jobId) {
        AwaitUntil.awaitUntil(() -> "SUCCEEDED".equals(inspect(gateway).state()), Duration.ofSeconds(5));
        assertThat(inspect(gateway).jobId()).isEqualTo(jobId);
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap inspect(McpToolGateway gateway) {
        return new McpEntrypointFixture.StatusMap((Map<String, Object>) gateway.invoke(
                "manage_project_index",
                Map.of("action", "inspect", "projectRoot", projectRoot.toString(), "verbose", true)));
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><packaging>pom</packaging>
                  <modules><module>module-a</module></modules></project>
                """);
        write(root.resolve("module-a/pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><packaging>jar</packaging></project>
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
            return new PluginDescriptor("blocking-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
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
                        "SyntheticService", "module-a.SyntheticService", "SyntheticService", "SyntheticService",
                        "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(), "blocking-fixture",
                        "fixture-generation", List.of(new Evidence("blocking-fixture",
                        "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService",
                        "fixture", Confidence.EXACT))));
            });
        }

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
    }
}
