package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaRetrievalCliSynchronousIndexTest {
    @TempDir
    Path projectRoot;

    @Test
    void indexCommandBlocksUntilSyntheticIndexerCompletesAndPrintsFinalStatusOnly() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)));
        ExecutorService executor = Executors.newSingleThreadExecutor();

        // 126: use --format plain for the text rendering that includes freshness=FRESH text
        Future<Invocation> pending = executor.submit(() -> invoke(facade, "index", projectRoot.toString(), "--format", "plain"));

        assertThat(plugin.awaitStarted()).isTrue();
        assertThat(pending.isDone()).isFalse();
        plugin.release();
        Invocation invocation = pending.get(5, TimeUnit.SECONDS);
        executor.shutdownNow();

        assertThat(invocation.exitCode()).isZero();
        assertThat(invocation.stderr()).isEmpty();
        assertThat(invocation.stdout())
                .contains("freshness=FRESH")
                .contains("artifactGenerationId=generation-")
                .doesNotContain("state=")
                .doesNotContain("jobId=")
                .doesNotContain("INDEXING");
    }

    @Test
    void indexCommandFailsSynchronouslyWhenProjectWriterLockIsHeld() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)));

        try (IndexWriterLock.LockHandle ignored = new IndexWriterLock().tryAcquire(projectRoot).orElseThrow()) {
            // 126: use --format plain to get text rendering with freshness=FAILED
            Invocation invocation = invoke(facade, "index", projectRoot.toString(), "--format", "plain");

            assertThat(invocation.exitCode()).isEqualTo(1);
            assertThat(invocation.stderr()).isEmpty();
            assertThat(invocation.stdout())
                    .contains("freshness=FAILED")
                    .contains("diagnostics=1")
                    .doesNotContain("state=")
                    .doesNotContain("jobId=")
                    .doesNotContain("INDEXING");
            assertThat(plugin.startedCount()).isZero();
        }
    }

    private Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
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

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    private static final class BlockingPlugin implements RetrievalPlugin {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private int startedCount;

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("blocking-cli-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                startedCount++;
                started.countDown();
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
                        "blocking-cli-fixture", "fixture-generation", List.of(new Evidence("blocking-cli-fixture",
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
            return startedCount;
        }
    }
}
