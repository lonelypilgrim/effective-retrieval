package io.effective.retrieval.mcp;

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

/**
 * Feature 518 — a gateway held INSIDE a forced reindex, so retrieval tools answer from the last completed
 * generation and carry {@code index.indexing_in_progress}. That is the only diagnostic {@code get_artifact} and
 * {@code traverse} emit on success, so their "carries a diagnostic" states (FR-003) are served here. The pattern is
 * {@code McpAsyncRetrievalDuringIndexingTest}'s: a plugin whose extractor blocks on a latch the fixture releases.
 */
final class ServedReplyIndexingFixture implements AutoCloseable {

    static final String ARTIFACT = "java.class:module-a.SyntheticService";

    private final BlockingPlugin plugin = new BlockingPlugin();
    private final Path root;
    final McpToolGateway gateway;
    private String jobId;

    ServedReplyIndexingFixture(Path root) throws Exception {
        this.root = root;
        write(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion><packaging>pom</packaging>"
                + "<modules><module>module-a</module></modules></project>");
        write(root.resolve("module-a/pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><packaging>jar</packaging></project>");
        write(root.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
        gateway = McpServerMain.gatewayWithRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);
        reindex(false);
        plugin.awaitStarted(1);
        plugin.release();
        awaitState("SUCCEEDED");
        plugin.blockNextRun();
        jobId = reindex(true);
        plugin.awaitStarted(2);
    }

    @SuppressWarnings("unchecked")
    private String reindex(boolean force) {
        Map<String, Object> status = (Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString(), "force", force));
        return String.valueOf(status.get("jobId"));
    }

    @SuppressWarnings("unchecked")
    private void awaitState(String expected) {
        AwaitUntil.awaitUntil(() -> expected.equals(((Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", root.toString()))).get("state")), Duration.ofSeconds(30));
    }

    @Override
    public void close() {
        plugin.release();
        if (jobId != null) {
            awaitState("SUCCEEDED");
        }
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class BlockingPlugin implements RetrievalPlugin {
        private final AtomicInteger started = new AtomicInteger();
        private volatile CountDownLatch release = new CountDownLatch(1);

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("served-reply-518-blocking", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                started.incrementAndGet();
                try {
                    if (!release.await(600, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("served-reply-518 blocking indexer timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return List.of(new Artifact(ARTIFACT, "java.class", "module-a", "SyntheticService",
                        "module-a.SyntheticService", "SyntheticService", "SyntheticService",
                        "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(), "served-reply-518-blocking",
                        "fixture-generation", List.of(new Evidence("served-reply-518-blocking",
                        "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService", "fixture",
                        Confidence.EXACT))));
            });
        }

        void awaitStarted(int expected) {
            AwaitUntil.awaitUntil(() -> started.get() >= expected, Duration.ofSeconds(30));
        }

        void blockNextRun() {
            release = new CountDownLatch(1);
        }

        void release() {
            release.countDown();
        }
    }
}
