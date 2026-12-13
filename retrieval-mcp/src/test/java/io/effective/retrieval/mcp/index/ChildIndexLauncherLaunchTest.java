package io.effective.retrieval.mcp.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 532 (D9, D11, D8 rule 4): the launcher's own work around a real child JVM. Earlier jobs' files go before
 * a start; the OOM marker counts only inside the log's last 64 KiB; an interrupted wait (the coordinator closing)
 * stops and reaps the child and is not reported as a timeout.
 */
@Timeout(120)
class ChildIndexLauncherLaunchTest {
    private static final String CLASS_PATH =
            System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));

    @TempDir
    Path root;

    private final List<ProcessHandle> children = new CopyOnWriteArrayList<>();

    @AfterEach
    void reap() {
        children.forEach(ProcessHandle::destroyForcibly);
    }

    @Test
    void filesFromAnEarlierJobAreClearedBeforeTheChildStarts() throws Exception {
        Path directory = ChildIndexLauncher.childDirectory(root);
        Files.createDirectories(directory.resolve("kept-directory"));
        Files.writeString(directory.resolve("index-job-old.log"), "old log");
        Files.writeString(directory.resolve("index-job-old.result.json"), "{}");

        ChildExit exit = launcher(ChildFixtureMains.ExitSevenMain.class, 60, Map.of())
                .launch(root, "index-job-new", false);

        assertThat(exit.launched()).isTrue();
        assertThat(exit.exitStatus()).isEqualTo(7);
        try (Stream<Path> files = Files.list(directory)) {
            assertThat(files.map(file -> file.getFileName().toString()).sorted())
                    .containsExactly("index-job-new.log", "kept-directory");
        }
        assertThat(Files.readString(ChildIndexLauncher.logPath(root, "index-job-new"))).contains("exiting with 7");
    }

    @ParameterizedTest(name = "{0} bytes after the marker -> marker seen: {1}")
    @CsvSource({"1000, true", "60000, true", "70000, false"})
    void theMarkerCountsOnlyInsideTheLogsLast64KiB(int noiseBytes, boolean seen) {
        ChildExit exit = launcher(ChildFixtureMains.MarkerThenNoiseMain.class, 60,
                Map.of("FIXTURE_NOISE_BYTES", Integer.toString(noiseBytes))).launch(root, "index-job-marker", false);

        assertThat(exit.exitStatus()).isEqualTo(1);
        assertThat(exit.oomMarker()).isEqualTo(seen);
        assertThat(ChildOutcomeClassifier.classify(exit))
                .contains(seen ? ChildCause.OUT_OF_MEMORY : ChildCause.EXIT_NONZERO);
    }

    @Test
    void anInterruptedWaitStopsAndReapsTheChildAndIsNotATimeout() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        ChildIndexLauncher launcher = launcher(ChildFixtureMains.SleepMain.class, 600, Map.of())
                .withStartObserver(handle -> {
                    children.add(handle);
                    started.countDown();
                });
        AtomicReference<ChildExit> exit = new AtomicReference<>();
        AtomicBoolean interruptRestored = new AtomicBoolean();
        Thread job = new Thread(() -> {
            exit.set(launcher.launch(root, "index-job-interrupted", false));
            interruptRestored.set(Thread.currentThread().isInterrupted());
        });

        job.start();
        assertThat(started.await(60, TimeUnit.SECONDS)).isTrue();
        job.interrupt();
        job.join(TimeUnit.SECONDS.toMillis(60));

        assertThat(job.isAlive()).isFalse();
        assertThat(exit.get().timedOut()).isFalse();
        assertThat(exit.get().serverDestroyed()).isTrue();
        assertThat(interruptRestored).as("the caller still sees its interrupt").isTrue();
        assertThat(children).hasSize(1).allSatisfy(child -> assertThat(child.isAlive()).isFalse());
        assertThat(ChildOutcomeClassifier.classify(exit.get())).as("a server-sent signal is not 'killed'")
                .isEqualTo(Optional.of(ChildCause.EXIT_NONZERO));
    }

    private ChildIndexLauncher launcher(Class<?> main, int timeoutSeconds, Map<String, String> extraEnvironment) {
        Map<String, String> environment = new HashMap<>(System.getenv());
        environment.putAll(extraEnvironment);
        return new ChildIndexLauncher(new IndexIsolationConfig(IndexExecution.CHILD, List.of(), timeoutSeconds),
                main.getName(), Path.of(System.getProperty("java.home")), CLASS_PATH, environment, List.of(),
                flag -> true, 8L * 1024 * 1024 * 1024).withStartObserver(children::add);
    }
}
