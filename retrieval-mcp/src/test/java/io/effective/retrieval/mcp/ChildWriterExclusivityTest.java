package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ChildTestSupport.FACTORY;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.mcp.index.IndexChildMain;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 532 (T021; FR-009, SC-004): while a child reindex runs, and while the server loads what the child
 * published, a third writer on the CLI path (another JVM) is refused; after the terminal state it is admitted.
 */
@Timeout(300)
class ChildWriterExclusivityTest {
    @TempDir
    Path root;

    @Test
    void aThirdWriterIsRefusedDuringTheChildAndTheLoadAndAdmittedAfter() throws Exception {
        ChildTestSupport.writeLargeJavaProject(root, 300);
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<ProcessHandle> child = new AtomicReference<>();
        McpRetrievalFacade facade = McpRetrievalFacade.withChildLauncher(FACTORY,
                ChildTestSupport.launcher(IndexChildMain.class, 600, List.of("-Xint"), handle -> {
                    child.set(handle);
                    started.countDown();
                }));
        CountDownLatch exited = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        facade.afterChildExitObserverForTest = () -> {
            exited.countDown();
            try {
                release.await(120, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        };

        RetrievalStatus submitted = facade.indexProject(root, false, 300);
        assertThat(started.await(120, TimeUnit.SECONDS)).isTrue();
        assertThat(probe()).as("during the child run").isEqualTo("busy");
        assertThat(child.get().isAlive()).as("the probe ran while the child was alive").isTrue();

        assertThat(exited.await(240, TimeUnit.SECONDS)).isTrue();
        try {
            assertThat(probe()).as("between the child's exit and the load").isEqualTo("busy");
        } finally {
            release.countDown();
        }

        AsyncIndexReleaseFixture.awaitTerminal(facade, root, Duration.ofSeconds(120), submitted.jobId());
        assertThat(new AsyncIndexJobStore().load(root).orElseThrow().state()).isEqualTo(AsyncIndexState.SUCCEEDED);
        assertThat(probe()).as("after the terminal state").isEqualTo("free");
    }

    private String probe() throws Exception {
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", ChildTestSupport.CLASS_PATH,
                ChildProcessFixtureMains.WriterProbeMain.class.getName(), root.toString())
                .redirectErrorStream(true)
                .start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as(out).isZero();
        return out;
    }
}
