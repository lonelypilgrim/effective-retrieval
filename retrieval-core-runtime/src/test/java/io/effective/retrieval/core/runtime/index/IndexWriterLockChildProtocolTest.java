package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 532 (T008, plan D4, FR-009): the two-lock protocol, exercised with real second JVMs, because a file lock
 * only means something between processes.
 */
class IndexWriterLockChildProtocolTest {
    private static final long WAIT_SECONDS = 30;

    @TempDir
    Path root;

    private final List<Process> started = new ArrayList<>();

    @BeforeEach
    void workspace() throws IOException {
        Files.createDirectories(IndexingCoordinator.workspacePath(root));
    }

    @AfterEach
    void reap() throws InterruptedException {
        for (Process process : started) {
            process.destroyForcibly();
            process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aHeldChildLockMakesEveryWriterBusyAndLeavesTheMainLockFree() throws Exception {
        Process holder = start("hold-child");
        assertThat(firstLine(holder)).isEqualTo("held");
        IndexWriterLock lock = new IndexWriterLock();

        assertThat(lock.tryAcquire(root)).isEmpty();
        assertThat(lock.tryAcquireForIndex(root)).isEmpty();
        try (AsyncIndexingCoordinator coordinator = new AsyncIndexingCoordinator(new AsyncIndexJobStore(),
                new IndexWriterLock(), (projectRoot, force) -> {
                    throw new AssertionError("no job may start while a child holds the child lock");
                }, Clock.systemUTC(), 1)) {
            AsyncIndexJobState state = coordinator.submit(root, false, 300);
            assertThat(state.jobId()).isNull();
            assertThat(state.state()).isEqualTo(AsyncIndexState.RUNNING);
            assertThat(state.diagnostics()).extracting(d -> d.code()).containsExactly("index.duplicate_writer");
        }
        assertThat(rawLockIsFree(mainLock())).as("a busy writer must not keep the main lock").isTrue();

        holder.getOutputStream().close();
        assertThat(holder.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        try (var handle = lock.tryAcquire(root).orElseThrow()) {
            assertThat(handle.lockPath()).isEqualTo(mainLock());
        }
    }

    @Test
    void aSuccessfulProbeIsReleasedSoAChildProcessCanTakeTheChildLock() throws Exception {
        Files.createFile(childLock());
        try (var main = new IndexWriterLock().tryAcquire(root).orElseThrow()) {
            Process child = start("delegate");
            assertThat(firstLine(child)).isEqualTo("granted");
            child.getOutputStream().close();
            assertThat(child.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(main.lockPath()).isEqualTo(mainLock());
        }
    }

    @Test
    void delegationWithNoMainLockHolderIsRefusedAndKeepsNoLock() throws Exception {
        Process child = start("delegate");
        assertThat(firstLine(child)).isEqualTo("refused");

        assertThat(rawLockIsFree(mainLock())).isTrue();
        assertThat(rawLockIsFree(childLock())).isTrue();
        Optional<IndexWriterLock.LockHandle> writer = new IndexWriterLock().tryAcquire(root);
        assertThat(writer).isPresent();
        writer.get().close();
        child.getOutputStream().close();
    }

    @Test
    void delegationInsideTheProcessHoldingTheMainLockIsRefused() throws Exception {
        try (var main = new IndexWriterLock().tryAcquire(root).orElseThrow()) {
            assertThat(new IndexWriterLock().acquireDelegated(root)).isEmpty();

            Process holder = start("hold-child");
            assertThat(firstLine(holder)).as("the refused delegation must not keep the child lock").isEqualTo("held");
            holder.getOutputStream().close();
            assertThat(main.lockPath()).isEqualTo(mainLock());
        }
    }

    @Test
    void aDelegatedHandleCoversTheRootAndReleasesOnlyTheChildLock() throws Exception {
        Process parent = start("hold-main");
        assertThat(firstLine(parent)).isEqualTo("held");

        IndexWriterLock.LockHandle delegated = new IndexWriterLock().acquireDelegated(root).orElseThrow();
        delegated.requireRoot(root);
        assertThat(delegated.lockPath()).isEqualTo(childLock());
        assertThat(delegated.projectRoot()).isEqualTo(root.toAbsolutePath().normalize());
        Process rival = start("hold-child");
        assertThat(firstLine(rival)).as("one child at a time").isEqualTo("busy");
        delegated.close();

        Process next = start("hold-child");
        assertThat(firstLine(next)).isEqualTo("held");
        assertThat(rawLockIsFree(mainLock())).as("the parent still holds the main lock").isFalse();
        next.getOutputStream().close();
        parent.getOutputStream().close();
    }

    @Test
    void killingTheChildLockHolderFreesTheProjectWithinTenSeconds() throws Exception {
        Process holder = start("hold-child");
        assertThat(firstLine(holder)).isEqualTo("held");
        assertThat(new IndexWriterLock().tryAcquire(root)).isEmpty();

        holder.destroyForcibly();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        Optional<IndexWriterLock.LockHandle> writer = Optional.empty();
        while (writer.isEmpty() && System.nanoTime() < deadline) {
            writer = new IndexWriterLock().tryAcquire(root);
            if (writer.isEmpty()) {
                Thread.sleep(50);
            }
        }
        assertThat(writer).isPresent();
        writer.get().close();
    }

    private Path mainLock() {
        return IndexingCoordinator.workspacePath(root).toAbsolutePath().normalize().resolve("index-writer.lock");
    }

    private Path childLock() {
        return IndexingCoordinator.workspacePath(root).toAbsolutePath().normalize()
                .resolve(IndexWriterLock.CHILD_LOCK_FILE);
    }

    /** True when no process holds {@code file}. Only ever used on a lock this JVM does not hold. */
    private static boolean rawLockIsFree(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                return false;
            }
            lock.release();
            return true;
        }
    }

    private Process start(String mode) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(java, "-cp", classpath, LockProtocolChild.class.getName(), mode,
                root.toString()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        started.add(process);
        return process;
    }

    private static String firstLine(Process process) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            return executor.submit(() -> process.inputReader().readLine()).get(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    /** The second process: holds a lock (or asks for delegation), says so on one line, waits for stdin EOF. */
    public static final class LockProtocolChild {
        public static void main(String[] args) throws Exception {
            Path root = Path.of(args[1]);
            switch (args[0]) {
                case "hold-main" -> {
                    Optional<IndexWriterLock.LockHandle> handle = new IndexWriterLock().tryAcquire(root);
                    report(handle.isPresent() ? "held" : "busy");
                    waitForEof();
                    handle.ifPresent(IndexWriterLock.LockHandle::close);
                }
                case "hold-child" -> {
                    Path file = IndexingCoordinator.workspacePath(root).resolve(IndexWriterLock.CHILD_LOCK_FILE);
                    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE,
                            StandardOpenOption.WRITE)) {
                        FileLock lock = channel.tryLock();
                        report(lock != null ? "held" : "busy");
                        waitForEof();
                    }
                }
                case "delegate" -> {
                    Optional<IndexWriterLock.LockHandle> handle = new IndexWriterLock().acquireDelegated(root);
                    report(handle.isPresent() ? "granted" : "refused");
                    waitForEof();
                    handle.ifPresent(IndexWriterLock.LockHandle::close);
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
        }

        private static void report(String line) {
            System.out.println(line);
            System.out.flush();
        }

        private static void waitForEof() throws IOException {
            while (System.in.read() >= 0) {
                // drain until the test closes our stdin
            }
        }
    }
}
