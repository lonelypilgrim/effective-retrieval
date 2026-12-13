package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static io.effective.retrieval.cluster.core.ClusterStateFixtures.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Phase.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Availability.*;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Category.*;
import static org.junit.jupiter.api.Assertions.*;

class ClusterStateRestartTest {
    @ParameterizedTest
    @EnumSource(value = ClusterStateStore.Phase.class, names = {"AFTER_SLOT_FORCE", "BEFORE_ACTIVE_CONTROL", "AFTER_ACTIVE_CONTROL"})
    void pendingResetCrashKeepsFenceUntilReplacementCommit(ClusterStateStore.Phase boundary,
                                                         @TempDir Path temp) throws Exception {
        Path workspace = temp.resolve("workspace");
        ClusterPendingResetTest.pending(workspace);
        byte[] intent = Files.readAllBytes(controlPath(workspace));

        runChild(temp, workspace, "reset", boundary, "", 86);

        var loaded = new ClusterStateStore().load(workspace);
        if (boundary == AFTER_ACTIVE_CONTROL) {
            assertEquals(AVAILABLE, loaded.availability());
            assertEquals(snapshot("C"), loaded.snapshot());
            assertEquals(lineage("C"), loaded.lineage());
        } else {
            assertEquals(UNAVAILABLE, loaded.availability());
            assertTrue(loaded.pendingInvalidation());
            assertArrayEquals(intent, Files.readAllBytes(controlPath(workspace)));
            assertNull(loaded.snapshot());
            var repaired = new ClusterStateStore().resetPending(workspace, snapshot("D"), lineage("D"), "signature-D");
            assertTrue(repaired.intentionalReset());
            assertEquals(snapshot("D"), new ClusterStateStore().load(workspace).snapshot());
        }
        assertTrue(JSON.readTree(controlPath(workspace).toFile()).path("previous").isNull());
    }

    @ParameterizedTest
    @EnumSource(value = ClusterStateStore.Phase.class, names = {"AFTER_SLOT_FORCE", "BEFORE_ACTIVE_CONTROL", "AFTER_ACTIVE_CONTROL"})
    void childPublicationCrashSelectsOnlyTheCommittedVersion(ClusterStateStore.Phase boundary,
                                                            @TempDir Path temp) throws Exception {
        Path workspace = temp.resolve("workspace");
        publish(workspace, "A");
        publish(workspace, "B");
        var before = committedBytes(workspace);
        runChild(temp, workspace, "publish", boundary, "", 86);
        var loaded = new ClusterStateStore().load(workspace);
        String expected = boundary == AFTER_ACTIVE_CONTROL ? "C" : "B";
        assertEquals(AVAILABLE, loaded.availability());
        assertEquals(snapshot(expected), loaded.snapshot());
        assertEquals(lineage(expected), loaded.lineage());
        assertEquals("signature-" + expected, loaded.projectionSignature());
        if (boundary != AFTER_ACTIVE_CONTROL) { assertCommittedBytes(before, workspace); }
        Files.writeString(currentSlot(workspace), "damage selected commit");
        assertEquals(snapshot(boundary == AFTER_ACTIVE_CONTROL ? "B" : "A"),
                new ClusterStateStore().load(workspace).snapshot());
    }

    @Test
    void interruptedFirstPublicationNeverPromotesCompleteCandidate(@TempDir Path temp) throws Exception {
        Path workspace = temp.resolve("workspace");
        runChild(temp, workspace, "publish", AFTER_SLOT_FORCE, "", 86);
        assertFalse(Files.exists(controlPath(workspace)));
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(INCOMPLETE, loaded.failure().category());
        assertNull(loaded.snapshot());
    }

    @ParameterizedTest
    @EnumSource(value = ClusterStateStore.Phase.class, names = {"AFTER_INTENT_CONTROL", "AFTER_INTENT_DURABLE"})
    void childIntentCrashRefusesHistoryUntilFreshRetry(ClusterStateStore.Phase boundary, @TempDir Path temp) throws Exception {
        Path workspace = temp.resolve("workspace");
        var a = publish(workspace, "A");
        var b = publish(workspace, "B");
        byte[] aBytes = Files.readAllBytes(slot(workspace, a.reference().slot()));
        byte[] bBytes = Files.readAllBytes(slot(workspace, b.reference().slot()));
        runChild(temp, workspace, "invalidate", boundary, "", 86);
        assertArrayEquals(aBytes, Files.readAllBytes(slot(workspace, a.reference().slot())));
        assertArrayEquals(bBytes, Files.readAllBytes(slot(workspace, b.reference().slot())));
        assertPending(workspace);
        assertTrue(new ClusterStateStore().invalidate(workspace).retired());
        assertEquals(ABSENT, new ClusterStateStore().load(workspace).availability());
    }

    @Test
    void childCrashBetweenCurrentAndPriorRetirementNeverRecoversPrior(@TempDir Path temp) throws Exception {
        Path workspace = temp.resolve("workspace");
        var a = publish(workspace, "A");
        var b = publish(workspace, "B");
        byte[] aBytes = Files.readAllBytes(slot(workspace, a.reference().slot()));
        runChild(temp, workspace, "invalidate", AFTER_RETIRE, "slot-" + b.reference().slot() + ".json", 86);
        assertFalse(Files.exists(slot(workspace, b.reference().slot())));
        assertArrayEquals(aBytes, Files.readAllBytes(slot(workspace, a.reference().slot())));
        assertPending(workspace);
        assertTrue(new ClusterStateStore().invalidate(workspace).retired());
        assertFalse(Files.exists(slot(workspace, a.reference().slot())));
    }

    @Test
    void childVisibleIntentForceFailureLeavesAllDataAndFreshRetryForcesFirst(@TempDir Path temp) throws Exception {
        Path workspace = temp.resolve("workspace");
        publish(workspace, "A");
        publish(workspace, "B");
        var before = inventory(workspace);
        runChild(temp, workspace, "intent-force", AFTER_INTENT_CONTROL, "", 87);
        for (var entry : before.entrySet()) {
            if (!entry.getKey().equals("cluster-state/control.json")) {
                assertArrayEquals(entry.getValue(), Files.readAllBytes(workspace.resolve(entry.getKey())));
            }
        }
        assertPending(workspace);
        AtomicBoolean forced = new AtomicBoolean();
        var retry = new ClusterStateStore((phase, path) -> {
            if (phase == FORCE_DIRECTORY && path.equals(directory(workspace))) { forced.set(true); }
            if (phase == BEFORE_RETIRE) { assertTrue(forced.get()); }
        });
        assertTrue(retry.invalidate(workspace).retired());
        assertEquals(ABSENT, new ClusterStateStore().load(workspace).availability());
    }

    @Test
    void twoCommitsWhileReaderHoldsOldControlRetryReplacedSlot(@TempDir Path workspace) throws Exception {
        var a = publish(workspace, "A");
        publish(workspace, "B");
        CountDownLatch observed = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        var reader = new ClusterStateStore((phase, path) -> {
            if (phase == AFTER_CONTROL_READ && attempts.incrementAndGet() == 1) {
                observed.countDown();
                await(resume);
            }
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var future = executor.submit(() -> reader.load(workspace));
            try {
                assertTrue(observed.await(10, TimeUnit.SECONDS));
                publish(workspace, "C");
                var d = publish(workspace, "D");
                assertEquals(a.reference().slot(), d.reference().slot(), "D replaces the old control's prior slot");
            } finally { resume.countDown(); }
            var loaded = future.get(10, TimeUnit.SECONDS);
            assertEquals(AVAILABLE, loaded.availability());
            assertEquals(snapshot("D"), loaded.snapshot());
            assertEquals(lineage("D"), loaded.lineage());
            assertEquals(2, attempts.get());
        }
    }

    @Test
    void failedSlotReadStillRechecksChangedControl(@TempDir Path workspace) {
        publish(workspace, "A");
        publish(workspace, "B");
        AtomicBoolean once = new AtomicBoolean();
        var reader = new ClusterStateStore((phase, path) -> {
            if (phase == READ_SLOT && once.compareAndSet(false, true)) {
                publish(workspace, "C");
                throw new IOException("old slot read failed after concurrent commit");
            }
        });
        var loaded = reader.load(workspace);
        assertEquals(AVAILABLE, loaded.availability());
        assertEquals(snapshot("C"), loaded.snapshot());
        assertEquals("signature-C", loaded.projectionSignature());
    }

    @Test
    void legacyReadRechecksBootstrapEvenWhenOldAttemptFails(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        AtomicBoolean once = new AtomicBoolean();
        var reader = new ClusterStateStore((phase, path) -> {
            if (phase == READ_LEGACY && once.compareAndSet(false, true)) {
                publish(workspace, "B");
                throw new IOException("legacy access failed while bootstrap committed");
            }
        });
        var loaded = reader.load(workspace);
        assertEquals(AVAILABLE, loaded.availability());
        assertEquals(snapshot("B"), loaded.snapshot());
        assertNotNull(loaded.reference());
        assertEquals("signature-B", loaded.projectionSignature());
    }

    @Test
    void healthyLegacyReadAlsoRechecksBootstrap(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        AtomicBoolean once = new AtomicBoolean();
        var reader = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_CONTROL_RECHECK && once.compareAndSet(false, true)) { publish(workspace, "B"); }
        });
        var loaded = reader.load(workspace);
        assertEquals(snapshot("B"), loaded.snapshot());
        assertNotNull(loaded.reference());
    }

    @Test
    void continuouslyChangingControlHasExactlyTwoAttempts(@TempDir Path workspace) {
        publish(workspace, "A");
        AtomicInteger changes = new AtomicInteger();
        var reader = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_CONTROL_RECHECK) { publish(workspace, "change-" + changes.incrementAndGet()); }
        });
        var loaded = reader.load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(TRANSIENT_CHANGED, loaded.failure().category());
        assertEquals(2, changes.get());
        assertNull(loaded.snapshot());
    }

    private static void assertPending(Path workspace) {
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertTrue(loaded.pendingInvalidation());
        assertNull(loaded.snapshot());
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) { throw new IOException("reader latch timed out"); }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("reader interrupted", ex);
        }
    }

    private static void runChild(Path temp, Path workspace, String operation, ClusterStateStore.Phase boundary,
                                 String filename, int expectedExit) throws Exception {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path output = temp.resolve("child-output.log");
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, ClusterStateCrashWorker.class.getName(), workspace.toString(), operation,
                boundary.name(), filename).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(child.waitFor(20, TimeUnit.SECONDS), "Child must reach its deterministic boundary");
            assertEquals(expectedExit, child.exitValue(), () -> {
                try { return Files.readString(output); }
                catch (IOException ex) { return ex.toString(); }
            });
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                assertTrue(child.waitFor(5, TimeUnit.SECONDS), "Child must be reaped");
            }
        }
    }
}
