package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

class SnapshotWriterOwnershipTest {
    private static final int WAIT_SECONDS = 20;
    private static final String BUSY = "index.concurrent_call";
    private static final String HELD = "HELD";
    private static final String FREE = "FREE";

    @TempDir Path temp;

    enum WriterOperation { IMPORT, EXPORT, REINDEX }

    @ParameterizedTest
    @EnumSource(WriterOperation.class)
    void oneOwnerAcrossProcessesAndBootstrap(WriterOperation operation) throws Exception {
        try (var source = new GenerationFixture(temp.resolve("source"));
                var target = new GenerationFixture(temp.resolve("target"))) {
            String g1 = build(target, "retainedBody");
            String g2 = build(source, "incomingBody");
            Path bundle = temp.resolve("input.bundle");
            Path destination = temp.resolve("existing.bundle");
            export(source, bundle);
            Files.writeString(destination, "previous export");
            Path orphan = target.workspace().resolve("import-tmp-previous");
            Files.createDirectories(orphan);
            Files.writeString(orphan.resolve("sentinel"), "previous attempt");

            Process child = startChild("hold", target.root);
            try {
                assertThat(awaitReady(child)).as("other process holds the real writer lock").isEqualTo(HELD);
                Map<String, String> before = SnapshotBundleTestFixtures.inventory(target.workspace());
                RetrievalStatus status = run(operation, target, bundle, destination);
                Map<String, String> after = SnapshotBundleTestFixtures.inventory(target.workspace());
                String generation = GenerationPublication.inspect(target.root).generation();

                assertAll(
                        () -> assertThat(status.freshness()).isEqualTo("FAILED"),
                        () -> assertThat(status.diagnostics()).extracting(Diagnostic::code).containsExactly(BUSY),
                        () -> assertThat(after).as("contender must leave all workspace files intact").isEqualTo(before),
                        () -> assertThat(generation).isEqualTo(g1),
                        () -> assertThat(Files.readString(destination)).isEqualTo("previous export"));
            } finally {
                stopHolder(child);
            }

            RetrievalStatus retry = run(operation, target, bundle, destination);
            assertThat(retry.freshness()).isEqualTo("FRESH");
            switch (operation) {
                case IMPORT -> assertThat(retry.artifactGenerationId()).isEqualTo(g2);
                case EXPORT -> {
                    assertThat(retry.artifactGenerationId()).isEqualTo(g1);
                    assertThat(new SnapshotBundleStore().verify(destination)).isEmpty();
                }
                case REINDEX -> assertThat(retry.artifactGenerationId()).isNotEqualTo(g1);
            }
        }
    }

    @Test
    void embeddedIndexRefusesInvalidRootsWithoutCreatingWorkspace() throws Exception {
        try (var fixture = new GenerationFixture(temp.resolve("wired"))) {
            Path missing = temp.resolve("missing");
            Path file = Files.writeString(temp.resolve("root-file"), "keep these bytes");
            assertAll(
                    () -> {
                        var status = fixture.service.indexProject(missing);
                        assertThat(status.freshness()).isEqualTo("FAILED");
                        assertThat(status.artifactGenerationId()).isNull();
                        assertThat(status.graphGenerationId()).isNull();
                        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                                .containsExactly("index.input_unreadable");
                    },
                    () -> assertThat(missing).doesNotExist(),
                    () -> assertThatThrownBy(() -> fixture.coordinator.index(file, false))
                            .isInstanceOfSatisfying(IndexAttemptFailure.class, failure ->
                                    assertThat(failure.diagnostic().code()).isEqualTo("index.input_unreadable")),
                    () -> assertThat(Files.readString(file)).isEqualTo("keep these bytes"),
                    () -> assertThat(IndexingCoordinator.workspacePath(file)).doesNotExist());
        }
    }

    @Test
    void writerLockFailureOnAReadableRootKeepsItsLockDiagnostic() throws Exception {
        Path project = Files.createDirectory(temp.resolve("readable-root"));
        Path lock = IndexingCoordinator.workspacePath(project).resolve("index-writer.lock");
        Files.createDirectories(lock);
        assertThatThrownBy(() -> new IndexWriterLock().tryAcquireForIndex(project))
                .isExactlyInstanceOf(IndexingException.class)
                .hasMessageContaining("Unable to acquire index writer lock");
        assertThat(lock).isDirectory();
    }

    @Test
    void pausedImportExcludesReindexInAnotherProcess() throws Exception {
        try (var source = new GenerationFixture(temp.resolve("source"));
                var target = new GenerationFixture(temp.resolve("target"));
                var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            build(target, "retainedBody");
            String g2 = build(source, "incomingBody");
            Path bundle = temp.resolve("input.bundle");
            export(source, bundle);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch resume = new CountDownLatch(1);
            target.coordinator.useBundleStore(new SnapshotBundleStore(Files::newInputStream, stage -> {
                if ("before-lucene".equals(stage)) {
                    entered.countDown();
                    awaitPromotion(resume);
                }
            }, BundleLimits.DEFAULT));

            var importing = worker.submit(() -> target.service.importSnapshot(bundle, true));
            String observed;
            Map<String, String> before;
            Map<String, String> after;
            try {
                assertThat(entered.await(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("import reached a real promotion boundary").isTrue();
                before = SnapshotBundleTestFixtures.inventory(target.workspace());
                observed = runChild("reindex", target.root);
                after = SnapshotBundleTestFixtures.inventory(target.workspace());
            } finally {
                resume.countDown();
            }
            RetrievalStatus result = importing.get(WAIT_SECONDS, TimeUnit.SECONDS);

            assertAll(
                    () -> assertThat(observed).as("competing embedded reindex").isEqualTo("FAILED:" + BUSY),
                    () -> assertThat(after).as("paused import state is unchanged by the contender").isEqualTo(before),
                    () -> assertThat(result.freshness()).isEqualTo("FRESH"),
                    () -> assertThat(result.artifactGenerationId()).isEqualTo(g2));
        }
    }

    @Test
    void sameJvmRefusalThroughAliasCannotReleaseOriginalProcessLock() throws Exception {
        Path root = Files.createDirectory(temp.resolve("target"));
        Path alias = Files.createSymbolicLink(temp.resolve("alias"), root);
        Path different = Files.createDirectory(temp.resolve("independent"));
        var writerLock = new IndexWriterLock();

        try (var ignored = writerLock.tryAcquire(root).orElseThrow()) {
            assertThat(runChild("probe", root)).as("initial kernel lock").isEqualTo(HELD);
            assertThat(writerLock.tryAcquire(alias.resolve("."))).as("same JVM alias").isEmpty();
            String afterOverlap = runChild("probe", root);
            String differentRoot = runChild("probe", different);

            assertAll(
                    () -> assertThat(afterOverlap).as("kernel lock after the overlap refusal").isEqualTo(HELD),
                    () -> assertThat(differentRoot).as("different root can proceed").isEqualTo(FREE));
        }
        assertThat(runChild("probe", root)).as("kernel lock after owner closes").isEqualTo(FREE);
    }

    @Test
    void ownedIndexCanBootstrapAndForceStillBypassesBundle() throws Exception {
        try (var source = new GenerationFixture(temp.resolve("source"));
                var target = new GenerationFixture(temp.resolve("target"))) {
            String g2 = build(source, "importedBody");
            Path bundle = target.root.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
            export(source, bundle);
            target.editAlpha("localBody");

            RetrievalStatus bootstrap = target.service.indexProject(target.root);
            assertThat(bootstrap.freshness()).isEqualTo("FRESH");
            assertThat(bootstrap.artifactGenerationId()).isEqualTo(g2);
            assertThat(bootstrap.diagnostics()).extracting(Diagnostic::code)
                    .contains(SnapshotDiagnosticCodes.IMPORTED);
            assertThat(target.search.getById(GenerationFixture.A).orElseThrow().summary()).contains("importedBody");

            RetrievalStatus forced = target.service.indexProjectForced(target.root);
            assertThat(forced.freshness()).isEqualTo("FRESH");
            assertThat(forced.artifactGenerationId()).isNotEqualTo(g2);
            assertThat(forced.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain(SnapshotDiagnosticCodes.IMPORTED);
            assertThat(target.search.getById(GenerationFixture.A).orElseThrow().summary()).contains("localBody");
        }
    }

    @Test
    void asyncJobBorrowsItsExistingOwnerThroughBootstrap() throws Exception {
        try (var source = new GenerationFixture(temp.resolve("source"));
                var target = new GenerationFixture(temp.resolve("target"))) {
            String g2 = build(source, "asyncBundleBody");
            export(source, target.root.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH));
            try (var coordinator = new AsyncIndexingCoordinator(new AsyncIndexJobStore(), new IndexWriterLock(),
                    (root, force, owner) -> {
                        var status = target.service.indexProjectOwned(root, force, owner);
                        owner.requireRoot(root);
                        return new AsyncIndexingCoordinator.IndexResult(status.artifactGenerationId(),
                                status.graphGenerationId(), status.diagnostics(), null);
                    }, Clock.systemUTC(), 1, ManifestFreshnessProbe.NONE)) {
                assertThat(coordinator.submit(target.root, false, 0).state()).isEqualTo(AsyncIndexState.RUNNING);
                AwaitUntil.awaitUntil(() -> coordinator.status(target.root).state() == AsyncIndexState.SUCCEEDED,
                        Duration.ofSeconds(WAIT_SECONDS));
                var result = coordinator.status(target.root);
                assertThat(result.artifactGenerationId()).isEqualTo(g2);
                assertThat(result.graphGenerationId()).isEqualTo(g2);
                assertThat(result.diagnostics()).extracting(Diagnostic::code).contains(SnapshotDiagnosticCodes.IMPORTED);
            }
            assertThat(runChild("probe", target.root)).isEqualTo(FREE);
        }
    }

    @Test
    void borrowedEntryPointsRejectClosedAndWrongRootHandles() throws Exception {
        try (var target = new GenerationFixture(temp.resolve("target"))) {
            Path other = Files.createDirectory(temp.resolve("other"));
            Path bundle = temp.resolve("absent.bundle");
            var writerLock = new IndexWriterLock();
            try (var wrong = writerLock.tryAcquire(other).orElseThrow()) {
                assertThatThrownBy(() -> target.service.indexProjectOwned(target.root, false, wrong))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("Index writer capability does not own this workspace.");
                assertThatThrownBy(() -> target.coordinator.importSnapshot(
                        bundle, target.workspace(), true, null, null, wrong))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("Index writer capability does not own this workspace.");
                assertThat(target.workspace()).doesNotExist();
                assertThat(runChild("probe", other)).isEqualTo(HELD);
            }

            var closed = writerLock.tryAcquire(target.root).orElseThrow();
            closed.close();
            var previous = SnapshotBundleTestFixtures.inventory(target.workspace());
            try (var current = writerLock.tryAcquire(target.root).orElseThrow()) {
                closed.close();
                assertThatThrownBy(() -> target.coordinator.index(target.root, false, closed))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("Index writer capability does not own this workspace.");
                assertThatThrownBy(() -> target.coordinator.exportSnapshot(target.workspace(), bundle, null, closed))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("Index writer capability does not own this workspace.");
                assertThat(SnapshotBundleTestFixtures.inventory(target.workspace())).isEqualTo(previous);
                assertThat(bundle).doesNotExist();
                assertThat(runChild("probe", target.root)).isEqualTo(HELD);
            }
        }
    }

    @Test
    void shutdownRetainsRunningOwnershipUntilWorkerFinally() throws Exception {
        Path active = Files.createDirectory(temp.resolve("active")).toRealPath();
        Path queued = Files.createDirectory(temp.resolve("queued")).toRealPath();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch shutdownObserved = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> workerThread = new AtomicReference<>();
        AtomicInteger queuedRuns = new AtomicInteger();
        var coordinator = new AsyncIndexingCoordinator(new AsyncIndexJobStore(), new IndexWriterLock(), (root, force) -> {
            if (root.equals(queued)) {
                queuedRuns.incrementAndGet();
            } else {
                workerThread.set(Thread.currentThread());
                started.countDown();
                waitForWorkerRelease(release, shutdownObserved);
            }
            return new AsyncIndexingCoordinator.IndexResult("worker-generation", "worker-generation", List.of(), null);
        }, Clock.systemUTC(), 1);

        String activeLock;
        String queuedLock;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> closing = null;
            try {
                assertThat(coordinator.submit(active, false, 0).state()).isEqualTo(AsyncIndexState.RUNNING);
                assertThat(started.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                assertThat(coordinator.submit(queued, false, 0).state()).isEqualTo(AsyncIndexState.ACCEPTED);
                // A worker interrupted by shutdown can signal before close returns.
                closing = executor.submit(() -> {
                    coordinator.close();
                    shutdownObserved.countDown();
                });

                assertThat(shutdownObserved.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("shutdown reached worker").isTrue();
                activeLock = runChild("probe", active);
                queuedLock = runChild("probe", queued);
            } finally {
                release.countDown();
                if (closing != null) {
                    closing.get(WAIT_SECONDS, TimeUnit.SECONDS);
                }
                coordinator.close();
                Thread activeWorker = workerThread.get();
                if (activeWorker != null) {
                    assertThat(activeWorker.join(Duration.ofSeconds(WAIT_SECONDS))).as("worker exited").isTrue();
                }
            }
        }

        awaitAcquisition(active);
        String afterRelease = runChild("probe", active);
        assertAll(
                () -> assertThat(activeLock).as("running worker still holds kernel lock").isEqualTo(HELD),
                () -> assertThat(queuedLock).as("never-started job holds no kernel lock").isEqualTo(FREE),
                () -> assertThat(afterRelease).as("exited worker released kernel lock").isEqualTo(FREE),
                () -> assertThat(queuedRuns).hasValue(0));
    }

    @Test
    void unhandledExceptionReleasesJvmReservation() throws Exception {
        Path root = Files.createDirectory(temp.resolve("target"));
        Path lockPath = IndexingCoordinator.workspacePath(root).resolve("index-writer.lock");
        Files.createDirectories(lockPath);
        var writerLock = new IndexWriterLock();

        assertThatThrownBy(() -> writerLock.tryAcquire(root)).isInstanceOf(IndexingException.class)
                .hasCauseInstanceOf(IOException.class);
        Files.delete(lockPath);
        try (var ignored = writerLock.tryAcquire(root).orElseThrow()) {
            assertThat(runChild("probe", root)).isEqualTo(HELD);
        }
        assertThat(runChild("probe", root)).isEqualTo(FREE);

        try (var coordinator = new AsyncIndexingCoordinator(new AsyncIndexJobStore(), writerLock,
                (project, force, owner) -> {
                    owner.requireRoot(project);
                    throw new IllegalStateException("fixture runner failure");
                }, Clock.systemUTC(), 1, ManifestFreshnessProbe.NONE)) {
            assertThat(coordinator.submit(root, false, 0).state()).isEqualTo(AsyncIndexState.RUNNING);
            AwaitUntil.awaitUntil(() -> coordinator.status(root).state() == AsyncIndexState.FAILED,
                    Duration.ofSeconds(WAIT_SECONDS));
            assertThat(coordinator.status(root).diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("index.job_failed");
        }
        awaitAcquisition(root);
        assertThat(runChild("probe", root)).isEqualTo(FREE);
    }

    @Test
    void failedAsyncDispatchDoesNotKeepAnOwnerOrRunningJob() throws Exception {
        Path root = Files.createDirectory(temp.resolve("target"));
        var store = new AsyncIndexJobStore() {
            @Override
            public void save(Path projectRoot, AsyncIndexJobState state) {
                throw new IndexingException("Fixture failed to persist start state", new IOException());
            }
        };
        try (var coordinator = new AsyncIndexingCoordinator(store, new IndexWriterLock(), (project, force) -> {
            throw new AssertionError("Runner must not start before the state is persisted");
        }, Clock.systemUTC(), 1)) {
            assertThatThrownBy(() -> coordinator.submit(root, false, 0)).isInstanceOf(IndexingException.class)
                    .hasMessage("Fixture failed to persist start state");
            assertThat(coordinator.status(root).state()).isEqualTo(AsyncIndexState.NOT_INDEXED);
            assertThat(runChild("probe", root)).isEqualTo(FREE);
        }
    }

    private static RetrievalStatus run(WriterOperation operation, GenerationFixture fixture, Path bundle,
                                       Path destination) {
        return switch (operation) {
            case IMPORT -> fixture.service.importSnapshot(bundle, true);
            case EXPORT -> fixture.service.exportSnapshot(destination);
            case REINDEX -> fixture.service.indexProjectForced(fixture.root);
        };
    }

    private static String build(GenerationFixture fixture, String marker) throws IOException {
        fixture.editAlpha(marker);
        RetrievalStatus result = fixture.service.indexProject(fixture.root);
        assertThat(result.freshness()).isEqualTo("FRESH");
        return result.artifactGenerationId();
    }

    private static void export(GenerationFixture source, Path bundle) throws IOException {
        new SnapshotBundleStore().export(source.workspace(), bundle, "fixture-profile");
    }

    private static void awaitPromotion(CountDownLatch resume) throws IOException {
        try {
            if (!resume.await(2L * WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IOException("Timed out waiting to resume import");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting to resume import", ex);
        }
    }

    private static void waitForWorkerRelease(CountDownLatch release, CountDownLatch shutdownObserved) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2L * WAIT_SECONDS);
        for (;;) {
            try {
                if (!release.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    throw new IllegalStateException("Worker did not receive release");
                }
                return;
            } catch (InterruptedException ex) {
                shutdownObserved.countDown();
            }
        }
    }

    private static void awaitAcquisition(Path root) {
        var lock = new IndexWriterLock();
        AwaitUntil.awaitUntil(() -> lock.tryAcquire(root).map(handle -> {
            handle.close();
            return true;
        }).orElse(false), Duration.ofSeconds(WAIT_SECONDS));
    }

    private Process startChild(String mode, Path root) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        return new ProcessBuilder(java, "--add-modules", "jdk.incubator.vector",
                "--enable-native-access=ALL-UNNAMED", "-cp", classpath, LockChild.class.getName(), mode,
                root.toString()).redirectError(ProcessBuilder.Redirect.appendTo(temp.resolve("child.log").toFile()))
                .start();
    }

    private String awaitReady(Process process) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = executor.submit(() -> process.inputReader().readLine());
            try {
                return ready.get(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception ex) {
                process.destroyForcibly();
                throw ex;
            }
        }
    }

    private String runChild(String mode, Path root) throws Exception {
        Process process = startChild(mode, root);
        try {
            assertThat(process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)).as("child %s completed", mode).isTrue();
            assertThat(process.exitValue()).as("child %s logs: %s", mode, Files.readString(temp.resolve("child.log")))
                    .isZero();
            return process.inputReader().readLine();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(WAIT_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    private void stopHolder(Process process) throws Exception {
        try {
            process.getOutputStream().close();
            assertThat(process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)).as("holder released and exited").isTrue();
            assertThat(process.exitValue()).as("holder logs: %s", Files.readString(temp.resolve("child.log"))).isZero();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(WAIT_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    public static final class LockChild {
        public static void main(String[] args) throws Exception {
            Path root = Path.of(args[1]);
            if ("reindex".equals(args[0])) {
                try (var fixture = new GenerationFixture(root)) {
                    RetrievalStatus result = fixture.service.indexProjectForced(root);
                    System.out.println(result.freshness() + ":" + result.diagnostics().stream()
                            .map(Diagnostic::code).findFirst().orElse(""));
                }
                return;
            }
            try (var handle = new IndexWriterLock().tryAcquire(root).orElse(null)) {
                if ("hold".equals(args[0])) {
                    if (handle == null) {
                        throw new IllegalStateException("Fixture holder could not acquire kernel lock");
                    }
                    System.out.println(HELD);
                    System.out.flush();
                    System.in.read();
                } else {
                    System.out.println(handle == null ? HELD : FREE);
                }
            }
        }
    }
}
