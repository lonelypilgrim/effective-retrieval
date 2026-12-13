package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class McpAsyncIndexProjectTest {
    @TempDir
    Path projectRoot;

    @Test
    void indexProjectReturnsBeforeDelayedSyntheticIndexerCompletes() throws Exception {
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = gateway(plugin);

        long started = System.nanoTime();
        McpEntrypointFixture.StatusMap status = index(gateway, projectRoot);
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();

        assertThat(elapsedMillis).isLessThan(2_000);
        assertThat(status.state()).isEqualTo("RUNNING");
        assertThat(status.freshness()).isEqualTo("INDEXING");
        assertThat(status.jobId()).startsWith("index-job-");
        assertThat(plugin.awaitStarted()).isTrue();
        plugin.release();
        awaitTerminal(gateway, status.jobId(), "SUCCEEDED");
    }

    @Test
    void duplicateSameRootIndexProjectReturnsExistingJobAndStartsNoSecondIndexer() throws Exception {
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = gateway(plugin);

        McpEntrypointFixture.StatusMap first = index(gateway, projectRoot);
        assertThat(plugin.awaitStarted()).isTrue();
        McpEntrypointFixture.StatusMap duplicate = index(gateway, projectRoot);

        assertThat(duplicate.state()).isEqualTo("RUNNING");
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.diagnostics()).extracting(d -> d.get("code")).containsExactly("index.duplicate_writer");
        assertThat(plugin.startedCount()).isEqualTo(1);
        plugin.release();
        awaitTerminal(gateway, first.jobId(), "SUCCEEDED");
    }

    @Test
    void foreignSameRootWriterReturnsRunningWithNullJobIdAndStartsNoIndexer() throws Exception {
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = gateway(plugin);

        try (IndexWriterLock.LockHandle ignored = new IndexWriterLock().tryAcquire(projectRoot).orElseThrow()) {
            // async-index-release-exempt: a foreign writer already holds the lock, so submit() returns the
            // foreignWriter status with a null jobId and starts no indexer -- the test name states the
            // property and the assertions pin it.
            McpEntrypointFixture.StatusMap status = index(gateway, projectRoot);

            assertThat(status.state()).isEqualTo("RUNNING");
            assertThat(status.jobId()).isNull();
            assertThat(status.diagnostics()).extracting(d -> d.get("code")).containsExactly("index.duplicate_writer");
            assertThat(plugin.startedCount()).isZero();
        }
    }

    @Test
    void completedFreshIndexProjectReturnsReusedWithoutStartingNewIndexer() throws Exception {
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = gateway(plugin);
        McpEntrypointFixture.StatusMap first = index(gateway, projectRoot);
        assertThat(plugin.awaitStarted()).isTrue();
        plugin.release();
        awaitTerminal(gateway, first.jobId(), "SUCCEEDED");

        // async-index-release-exempt: the preceding index completed and is still fresh, so submit()
        // takes the freshEnough path and returns REUSED without starting a new indexer. The assertions
        // below pin REUSED and an unchanged started-count.
        McpEntrypointFixture.StatusMap reused = index(gateway, projectRoot);

        assertThat(reused.state()).isEqualTo("REUSED");
        assertThat(reused.freshness()).isEqualTo("FRESH");
        assertThat(reused.artifactGenerationId()).startsWith("generation-");
        assertThat(plugin.startedCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aChangedPluginVersionOrRosterCannotReuseARecentAsyncJob(boolean versionChanged) throws Exception {
        DelayedPlugin old = new DelayedPlugin();
        McpToolGateway original = gateway(old);
        McpEntrypointFixture.StatusMap first = index(original, projectRoot);
        old.release();
        awaitTerminal(original, first.jobId(), "SUCCEEDED");
        McpEntrypointFixture.StatusMap oldGeneration = index(original, projectRoot);
        assertThat(oldGeneration.state()).isEqualTo("REUSED");

        DelayedPlugin current = new DelayedPlugin(versionChanged ? "0.1.1" : "0.1.0");
        RetrievalPlugin added = () -> new PluginDescriptor("added-fixture", "0.1.0",
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        McpToolGateway upgraded = versionChanged ? gateway(current) : gateway(current, added);
        McpEntrypointFixture.StatusMap refresh = index(upgraded, projectRoot);
        try {
            assertThat(refresh.state()).isEqualTo("RUNNING");
            assertThat(refresh.jobId()).isNotEqualTo(first.jobId());
            assertThat(current.awaitStarted()).isTrue();
        } finally {
            current.release();
        }
        awaitTerminal(upgraded, refresh.jobId(), "SUCCEEDED");
        // async-index-release-exempt: the new generation has completed and its plugin version matches.
        McpEntrypointFixture.StatusMap reused = index(upgraded, projectRoot);
        assertThat(reused.state()).isEqualTo("REUSED");
        assertThat(reused.artifactGenerationId()).isNotEqualTo(oldGeneration.artifactGenerationId());
        assertThat(current.startedCount()).isEqualTo(1);
    }

    @Test
    void invalidFreshnessTtlReturnsStableDiagnosticAndStartsNoIndexer() throws Exception {
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = gateway(plugin);

        @SuppressWarnings("unchecked")
        McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                // async-index-release-exempt: an out-of-range freshnessTtlSeconds is rejected inside
                // AsyncIndexingCoordinator.submit BEFORE executor.submit -- the test name states the property
                // it asserts, that no indexer is started.
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", projectRoot.toString(), "freshnessTtlSeconds", -1)));

        assertThat(status.state()).isEqualTo("NOT_INDEXED");
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).extracting(d -> d.get("code")).containsExactly("index.invalid_freshness_ttl");
        assertThat(plugin.startedCount()).isZero();
    }

    @Test
    void differentRootIndexProjectQueuesBehindProcessWideCap() throws Exception {
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = gateway(plugin);
        Path otherRoot = Files.createTempDirectory(projectRoot.getParent(), "synthetic-other-root");
        writeProject(otherRoot);

        McpEntrypointFixture.StatusMap running = index(gateway, projectRoot);
        assertThat(plugin.awaitStarted()).isTrue();
        McpEntrypointFixture.StatusMap queued = index(gateway, otherRoot);

        assertThat(running.state()).isEqualTo("RUNNING");
        assertThat(queued.state()).isEqualTo("ACCEPTED");
        assertThat(queued.startedAt()).isNull();
        assertThat(queued.queuePosition()).isEqualTo(1);
        assertThat(plugin.startedCount()).isEqualTo(1);
        plugin.release();
        awaitTerminal(gateway, running.jobId(), "SUCCEEDED");
        plugin.release();
        awaitTerminal(gateway, queued.jobId(), "SUCCEEDED", otherRoot);
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap index(McpToolGateway gateway, Path root) {
        return new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", root.toString())));
    }

    private McpToolGateway gateway(RetrievalPlugin... plugins) throws Exception {
        writeProject(projectRoot);
        return McpServerMain.gatewayWithRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of(plugins)), true);
    }

    private void awaitTerminal(McpToolGateway gateway, String jobId, String expectedState) throws Exception {
        awaitTerminal(gateway, jobId, expectedState, projectRoot);
    }

    @SuppressWarnings("unchecked")
    private void awaitTerminal(McpToolGateway gateway, String jobId, String expectedState, Path root) throws Exception {
        assertThatCode(() -> {
            for (int attempt = 0; attempt < 50; attempt++) {
                McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                        (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "projectRoot", root.toString())));
                if (expectedState.equals(status.state())) {
                    assertThat(status.jobId()).isEqualTo(jobId);
                    return;
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Timed out waiting for " + expectedState);
        }).doesNotThrowAnyException();
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), pom("module-a"));
        write(root.resolve("module-a/pom.xml"), pom());
        write(root.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

    private static final class DelayedPlugin implements RetrievalPlugin {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger startedCount = new AtomicInteger();
        private final String version;

        private DelayedPlugin() {
            this("0.1.0");
        }

        private DelayedPlugin(String version) {
            this.version = version;
        }

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("delayed-fixture", version, List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                startedCount.incrementAndGet();
                started.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("synthetic delayed indexer timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return List.of(new Artifact("java.class:module-a.SyntheticService", "java.class", "module-a",
                        "SyntheticService", "module-a.SyntheticService", "SyntheticService",
                        "SyntheticService", "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(),
                        "delayed-fixture", "fixture-generation", List.of(new Evidence("delayed-fixture",
                        "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService",
                        "fixture", Confidence.EXACT))));
            });
        }

        boolean awaitStarted() throws InterruptedException {
            return started.await(5, TimeUnit.SECONDS);
        }

        void release() {
            release.countDown();
        }

        int startedCount() {
            return startedCount.get();
        }
    }
}
