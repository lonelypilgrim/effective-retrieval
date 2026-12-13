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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 437 through the real MCP gateway: a queued root whose promotion meets a foreign writer stays
 * observable by root-scoped inspect (without rebinding or starting work) and an explicit reindex later runs
 * its original job exactly once.
 */
class McpAsyncQueueFailureSafetyTest {
    private static final String RETRY = "index.queue_retry_required";
    private static final String DUPLICATE = "index.duplicate_writer";

    @TempDir
    Path tempDir;

    @Test
    void busyQueuedRootStaysInspectableAndExplicitReindexRunsItsOriginalJob() throws Exception {
        Path a = project("a");
        Path b = project("b");
        Path c = project("c");
        GatedPlugin plugin = new GatedPlugin();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin));
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, factory);
        IndexWriterLock.LockHandle foreignB = null;
        Map<Path, String> jobs = new LinkedHashMap<>();
        try {
            assertThat(track(jobs, a, reindex(gateway, a)).state()).isEqualTo("RUNNING");
            plugin.awaitStarted(a);
            McpEntrypointFixture.StatusMap acceptedB = track(jobs, b, reindex(gateway, b));
            McpEntrypointFixture.StatusMap acceptedC = track(jobs, c, reindex(gateway, c));
            assertThat(acceptedB.state()).isEqualTo("ACCEPTED");
            assertThat(acceptedB.queuePosition()).isEqualTo(1);
            assertThat(acceptedC.queuePosition()).isEqualTo(2);
            assertThat(facade.activeProjectRootForTest()).isEqualTo(c);
            foreignB = new IndexWriterLock().tryAcquire(b).orElseThrow();

            plugin.release(a);
            // C's job needs the coordinator monitor held by the completion drain that visited busy B first.
            plugin.awaitStarted(c);

            int boundServices = facade.boundServiceCountForTest();
            McpEntrypointFixture.StatusMap observedB = inspect(gateway, b, true);
            assertThat(observedB.state()).isEqualTo("ACCEPTED");
            assertThat(observedB.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(observedB.queuePosition()).isEqualTo(1);
            assertThat(count(observedB, RETRY)).isEqualTo(1);
            assertThat(count(observedB, DUPLICATE)).isZero();
            assertThat(retryDiagnostic(observedB).get("recommendedAction")).asString()
                    .contains("manage_project_index action=reindex").contains("same projectRoot");
            McpEntrypointFixture.StatusMap concise = inspect(gateway, b, false);
            assertThat(concise.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(concise.payload()).doesNotContainKey("diagnostics");
            assertThat(facade.activeProjectRootForTest()).as("root-scoped inspect never rebinds").isEqualTo(c);
            assertThat(facade.boundServiceCountForTest()).isEqualTo(boundServices);
            assertThat(plugin.starts()).containsExactly("a", "c");

            McpEntrypointFixture.StatusMap stillBusy = reindex(gateway, b);
            assertThat(stillBusy.state()).isEqualTo("ACCEPTED");
            assertThat(stillBusy.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(stillBusy.queuePosition()).isEqualTo(1);
            assertThat(count(stillBusy, RETRY)).isEqualTo(1);
            assertThat(count(stillBusy, DUPLICATE)).isEqualTo(1);
            assertThat(facade.activeProjectRootForTest()).as("reindex binds the requested root").isEqualTo(b);
            assertThat(plugin.starts()).containsExactly("a", "c");

            plugin.release(c);
            // Coordinator status keeps reporting C's live RUNNING state until the same monitor block that
            // runs the completion drain removes it, so a terminal read means that drain retried busy B.
            assertThat(AsyncIndexReleaseFixture.awaitTerminal(facade, c, acceptedC.jobId()).state())
                    .isEqualTo("SUCCEEDED");
            foreignB.close();
            foreignB = null;

            McpEntrypointFixture.StatusMap idle = inspect(gateway, b, true);
            assertThat(idle.state()).isEqualTo("ACCEPTED");
            assertThat(idle.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(count(idle, RETRY)).isEqualTo(1);
            assertThat(lockFree(b)).as("inspection alone started nothing").isTrue();
            assertThat(plugin.starts()).containsExactly("a", "c");

            McpEntrypointFixture.StatusMap rerun = reindex(gateway, b);
            assertThat(rerun.state()).isEqualTo("RUNNING");
            assertThat(rerun.jobId()).isEqualTo(acceptedB.jobId());
            assertThat(count(rerun, RETRY)).isZero();
            assertThat(count(rerun, DUPLICATE)).isZero();
            plugin.awaitStarted(b);
            plugin.release(b);
            assertThat(AsyncIndexReleaseFixture.awaitTerminal(facade, b, acceptedB.jobId()).state())
                    .isEqualTo("SUCCEEDED");
            assertThat(plugin.starts()).containsExactly("a", "c", "b");
        } finally {
            if (foreignB != null) {
                foreignB.close();
            }
            plugin.releaseAll();
            awaitTerminal(facade, jobs);
        }
    }

    @Test
    void pendingReindexAtFullCapacityRefreshesTheBusyNeighborWithoutWarningTheCaller() throws Exception {
        Path a = project("a");
        Path b = project("b");
        Path c = project("c");
        GatedPlugin plugin = new GatedPlugin();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin));
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, factory);
        Map<Path, String> jobs = new LinkedHashMap<>();
        try {
            track(jobs, a, reindex(gateway, a));
            plugin.awaitStarted(a);
            McpEntrypointFixture.StatusMap acceptedB = track(jobs, b, reindex(gateway, b));
            McpEntrypointFixture.StatusMap acceptedC = track(jobs, c, reindex(gateway, c));

            try (var foreignC = new IndexWriterLock().tryAcquire(c).orElseThrow()) {
                McpEntrypointFixture.StatusMap resubmitted = reindex(gateway, b);
                assertThat(resubmitted.state()).isEqualTo("ACCEPTED");
                assertThat(resubmitted.jobId()).isEqualTo(acceptedB.jobId());
                assertThat(count(resubmitted, DUPLICATE)).isEqualTo(1);
                assertThat(count(resubmitted, RETRY)).as("the caller's own entry was healthy").isZero();
                McpEntrypointFixture.StatusMap neighbor = inspect(gateway, c, true);
                assertThat(neighbor.jobId()).isEqualTo(acceptedC.jobId());
                assertThat(neighbor.queuePosition()).isEqualTo(2);
                assertThat(count(neighbor, RETRY)).isEqualTo(1);
            }
            assertThat(plugin.starts()).containsExactly("a");

            plugin.release(a);
            plugin.awaitStarted(b);
            plugin.release(b);
            plugin.awaitStarted(c);
            plugin.release(c);
            assertThat(AsyncIndexReleaseFixture.awaitTerminal(facade, c, acceptedC.jobId()).state())
                    .isEqualTo("SUCCEEDED");
            assertThat(plugin.starts()).containsExactly("a", "b", "c");
        } finally {
            plugin.releaseAll();
            awaitTerminal(facade, jobs);
        }
    }

    private static McpEntrypointFixture.StatusMap track(Map<Path, String> jobs, Path root,
            McpEntrypointFixture.StatusMap submitted) {
        if (submitted.jobId() != null) {
            jobs.putIfAbsent(root, submitted.jobId());
        }
        return submitted;
    }

    /**
     * Teardown: await every submitted job that is RUNNING under its own id, repeating until none is left. A
     * terminal read crosses the same coordinator monitor block that runs the completion drain, so a job that
     * drain dispatched is RUNNING on the next round. Idle queued jobs have no writer, and a job the pre-fix
     * coordinator dropped is never RUNNING under its id, so neither is awaited.
     */
    private static void awaitTerminal(McpRetrievalFacade facade, Map<Path, String> jobs) {
        Set<Path> finished = new LinkedHashSet<>();
        boolean progressed = true;
        while (progressed) {
            progressed = false;
            for (Map.Entry<Path, String> job : jobs.entrySet()) {
                if (finished.contains(job.getKey())) {
                    continue;
                }
                var status = facade.indexStatus(job.getKey());
                if (job.getValue().equals(status.jobId()) && "RUNNING".equals(status.state())) {
                    AsyncIndexReleaseFixture.awaitTerminal(facade, job.getKey(), job.getValue());
                    finished.add(job.getKey());
                    progressed = true;
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static McpEntrypointFixture.StatusMap reindex(McpToolGateway gateway, Path root) {
        return new McpEntrypointFixture.StatusMap((Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString())));
    }

    @SuppressWarnings("unchecked")
    private static McpEntrypointFixture.StatusMap inspect(McpToolGateway gateway, Path root, boolean verbose) {
        return new McpEntrypointFixture.StatusMap((Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", root.toString(), "verbose", verbose)));
    }

    private static long count(McpEntrypointFixture.StatusMap status, String code) {
        return status.diagnostics().stream().filter(d -> code.equals(d.get("code"))).count();
    }

    private static Map<String, Object> retryDiagnostic(McpEntrypointFixture.StatusMap status) {
        return status.diagnostics().stream().filter(d -> RETRY.equals(d.get("code"))).findFirst().orElseThrow();
    }

    private static boolean lockFree(Path root) {
        var probe = new IndexWriterLock().tryAcquire(root);
        probe.ifPresent(IndexWriterLock.LockHandle::close);
        return probe.isPresent();
    }

    private Path project(String name) throws Exception {
        Path root = tempDir.resolve(name);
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
                  <packaging>pom</packaging>
                </project>
                """);
        write(root.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
        return root.toAbsolutePath().normalize();
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    /** One plugin for every root; each root's extraction blocks on its own latch. */
    private static final class GatedPlugin implements RetrievalPlugin {
        private final Map<String, CountDownLatch> started = new ConcurrentHashMap<>();
        private final Map<String, CountDownLatch> releases = new ConcurrentHashMap<>();
        private final List<String> starts = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean releaseAll;

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("queue-gated-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((projectRoot, context) -> {
                String name = projectRoot.getFileName().toString();
                starts.add(name);
                latch(started, name).countDown();
                CountDownLatch release = latch(releases, name);
                try {
                    if (!releaseAll && !release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("gated extractor for " + name + " was never released");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return List.of(new Artifact("java.class:module-a.SyntheticService", "java.class", "module-a",
                        "SyntheticService", "module-a.SyntheticService", "SyntheticService", "SyntheticService",
                        "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(), "queue-gated-fixture",
                        "fixture-generation", List.of(new Evidence("queue-gated-fixture",
                        "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService",
                        "fixture", Confidence.EXACT))));
            });
        }

        void awaitStarted(Path root) throws InterruptedException {
            String name = root.getFileName().toString();
            assertThat(latch(started, name).await(30, TimeUnit.SECONDS)).as("extractor for %s started", name)
                    .isTrue();
        }

        void release(Path root) {
            latch(releases, root.getFileName().toString()).countDown();
        }

        void releaseAll() {
            releaseAll = true;
            releases.values().forEach(CountDownLatch::countDown);
        }

        List<String> starts() {
            synchronized (starts) {
                return List.copyOf(starts);
            }
        }

        private static CountDownLatch latch(Map<String, CountDownLatch> latches, String name) {
            return latches.computeIfAbsent(name, key -> new CountDownLatch(1));
        }
    }
}
