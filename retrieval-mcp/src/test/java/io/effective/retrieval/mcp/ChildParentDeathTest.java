package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.mcp.index.ChildIndexLauncher;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 532 (T020; FR-010, SC-004): when the server JVM dies, mid-run, its index child dies with it and both
 * writer locks come free within 10 s, whether the server was killed or closed normally.
 */
@Timeout(180)
class ChildParentDeathTest {
    private static final long BOUND_NANOS = TimeUnit.SECONDS.toNanos(10);

    @TempDir
    Path root;

    @TempDir
    Path logs;

    @Test
    void aKilledServerTakesItsChildWithIt() throws Exception {
        endServerMidRun(Process::destroyForcibly);
    }

    @Test
    void aServerClosedNormallyTakesItsChildWithIt() throws Exception {
        endServerMidRun(server -> {
            try {
                server.getOutputStream().close();
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        });
    }

    private void endServerMidRun(Consumer<Process> end) throws Exception {
        ChildTestSupport.writeLargeJavaProject(root, 400);
        Process server = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", ChildTestSupport.CLASS_PATH,
                ChildProcessFixtureMains.ParentDeathServerMain.class.getName(), root.toString())
                .redirectError(logs.resolve("server.err").toFile())
                .start();
        try {
            ProcessHandle child = childOf(server);
            awaitMidRun(child);
            assertThat(child.isAlive()).as("the child is mid-run when the server ends").isTrue();

            long ended = System.nanoTime();
            end.accept(server);

            child.onExit().get(10, TimeUnit.SECONDS);
            assertThat(child.isAlive()).isFalse();
            assertThat(server.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertBothLocksFreeBy(ended + BOUND_NANOS);
            assertTheChildWasIndexingAndWroteNoResult();
        } finally {
            server.destroyForcibly();
        }
    }

    private static ProcessHandle childOf(Process server) throws Exception {
        BufferedReader out = new BufferedReader(new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = out.readLine()) != null) {
            if (line.startsWith("child ")) {
                return ProcessHandle.of(Long.parseLong(line.substring("child ".length()).trim())).orElseThrow();
            }
        }
        throw new AssertionError("the server ended before its child started");
    }

    /**
     * The child takes its delegated lock within its first second; under {@code -Xint} it then indexes for tens of
     * seconds. Ending the server any earlier would test a child that is refused delegation, not one cut off mid-run.
     */
    private static void awaitMidRun(ProcessHandle child) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        long started = System.nanoTime();
        while (System.nanoTime() < deadline && child.isAlive()) {
            long cpuMillis = child.info().totalCpuDuration().map(java.time.Duration::toMillis)
                    .orElse(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            if (cpuMillis >= 3_000) {
                return;
            }
            Thread.sleep(100);
        }
    }

    /**
     * Non-vacuity: the child held its lock and was indexing (its log never says it was refused), and it was stopped
     * rather than left to finish: a child that outlived its server would complete the job and write a result.
     */
    private void assertTheChildWasIndexingAndWroteNoResult() throws java.io.IOException {
        Path directory = ChildIndexLauncher.childDirectory(root);
        try (var files = Files.list(directory)) {
            var names = files.map(path -> path.getFileName().toString()).toList();
            assertThat(names).as("the child had a log").anyMatch(name -> name.endsWith(".log"));
            assertThat(names).noneMatch(name -> name.endsWith(".result.json"));
            for (String log : names.stream().filter(name -> name.endsWith(".log")).toList()) {
                assertThat(Files.readString(directory.resolve(log))).doesNotContain("delegation refused");
            }
        }
    }

    /** {@code tryAcquireForIndex} takes the main lock and probes the child lock: success means both are free. */
    private void assertBothLocksFreeBy(long deadline) throws InterruptedException {
        while (true) {
            var handle = new IndexWriterLock().tryAcquireForIndex(root);
            if (handle.isPresent()) {
                handle.get().close();
                return;
            }
            assertThat(System.nanoTime()).as("both locks free within 10 s").isLessThan(deadline);
            Thread.sleep(100);
        }
    }
}
