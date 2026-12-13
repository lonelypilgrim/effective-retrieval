package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import static io.effective.retrieval.cluster.core.ClusterStateFixtures.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Phase.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Availability.*;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Category.*;
import static org.junit.jupiter.api.Assertions.*;

class ClusterStateFaultTest {
    @ParameterizedTest
    @EnumSource(value = ClusterStateStore.Phase.class, names = {
            "WRITE_FILE", "FORCE_FILE", "AFTER_SLOT_FORCE", "AFTER_SLOT_MOVE", "BEFORE_ACTIVE_CONTROL"})
    void failedThirdPublicationPreservesCurrentAndPrior(ClusterStateStore.Phase boundary, @TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        publish(workspace, "B");
        var committed = committedBytes(workspace);
        byte[] snapshotView = Files.readAllBytes(workspace.resolve("cluster-snapshot.json"));
        byte[] lineageView = Files.readAllBytes(workspace.resolve("cluster-lineage.json"));
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == boundary) { throw new IOException("candidate fault"); }
        });
        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> store.publish(workspace, snapshot("C"), lineage("C"), "signature-C"));
        assertFalse(failure.committed());
        assertEquals(ClusterSnapshotLoadException.Operation.PUBLISH, failure.operation());
        assertCommittedBytes(committed, workspace);
        assertArrayEquals(snapshotView, Files.readAllBytes(workspace.resolve("cluster-snapshot.json")));
        assertArrayEquals(lineageView, Files.readAllBytes(workspace.resolve("cluster-lineage.json")));
        assertEquals(snapshot("B"), new ClusterStateStore().load(workspace).snapshot());
        Files.writeString(currentSlot(workspace), "damage current after failed C");
        assertEquals(snapshot("A"), new ClusterStateStore().load(workspace).snapshot(),
                "Failed C must not consume the retained prior A");
    }

    @Test
    void unsupportedAtomicControlMoveDoesNotPublish(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        var committed = committedBytes(workspace);
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == MOVE_FILE && path.equals(controlPath(workspace))) {
                throw new AtomicMoveNotSupportedException("control.tmp", "control.json", "fixture");
            }
        });
        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> store.publish(workspace, snapshot("B"), lineage("B"), "signature-B"));
        assertEquals(IO, failure.category());
        assertFalse(failure.committed());
        assertCommittedBytes(committed, workspace);
        assertEquals(snapshot("A"), new ClusterStateStore().load(workspace).snapshot());
    }

    @Test
    void directoryForceBeforeControlIsPrecommitFailure(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        publish(workspace, "B");
        var committed = committedBytes(workspace);
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == FORCE_DIRECTORY) { throw new IOException("slot directory force failed"); }
        });
        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> store.publish(workspace, snapshot("C"), lineage("C"), "signature-C"));
        assertFalse(failure.committed());
        assertCommittedBytes(committed, workspace);
    }

    @Test
    void directoryForceAfterActiveRenameIsCommittedWarning(@TempDir Path workspace) {
        publish(workspace, "A");
        AtomicBoolean activeVisible = new AtomicBoolean();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == AFTER_ACTIVE_CONTROL) { activeVisible.set(true); }
            if (phase == FORCE_DIRECTORY && activeVisible.get()) { throw new IOException("postcommit force failure"); }
        });
        var outcome = store.publish(workspace, snapshot("B"), lineage("B"), "signature-B");
        assertTrue(outcome.committed());
        assertEquals(1, outcome.warnings().size());
        assertTrue(outcome.warnings().getFirst().committed());
        assertEquals(ClusterSnapshotLoadException.Operation.CLEANUP, outcome.warnings().getFirst().operation());
        assertEquals(snapshot("B"), new ClusterStateStore().load(workspace).snapshot());
    }

    @Test
    void blockedCompatibilityRefreshCannotRollBackCommittedState(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        Path blocked = directory(workspace).resolve("snapshot-view.tmp");
        Files.createDirectory(blocked);
        Files.writeString(blocked.resolve("keep"), "obstruction");
        var outcome = publish(workspace, "B");
        assertTrue(outcome.committed());
        assertEquals(1, outcome.warnings().size());
        assertTrue(outcome.warnings().getFirst().committed());
        assertEquals(snapshot("B"), new ClusterStateStore().load(workspace).snapshot());
        assertEquals(snapshot("A"), JSON.readValue(workspace.resolve("cluster-snapshot.json").toFile(),
                io.effective.retrieval.cluster.api.ClusterSnapshot.class));
    }

    @Test
    void convenienceSaveExposesCommittedCleanupWarning(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        Path blocked = directory(workspace).resolve("snapshot-view.tmp");
        Files.createDirectory(blocked);
        Files.writeString(blocked.resolve("keep"), "obstruction");
        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> new ClusterPersistence().save(workspace, snapshot("B"), lineage("B")));
        assertTrue(failure.committed());
        assertEquals(ClusterSnapshotLoadException.Operation.CLEANUP, failure.operation());
        assertEquals(snapshot("B"), new ClusterPersistence().load(workspace));
    }

    @Test
    void deterministicSlotReadFailureIsIoNotAbsence(@TempDir Path workspace) {
        publish(workspace, "A");
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == READ_SLOT) { throw new IOException("unreadable slot"); }
        });
        var loaded = store.load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(IO, loaded.failure().category());
        assertNull(loaded.snapshot());
    }

    @Test
    void unreadableControlCannotUseHealthyLegacy(@TempDir Path workspace) {
        publish(workspace, "A");
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == READ_CONTROL) { throw new IOException("unreadable control"); }
        });
        var loaded = store.load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(IO, loaded.failure().category());
    }

    @Test
    void failedBootstrapLeavesExactLegacyReadable(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        var before = inventory(workspace);
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_ACTIVE_CONTROL) { throw new IOException("bootstrap interrupted"); }
        });
        assertThrows(ClusterSnapshotLoadException.class,
                () -> store.publish(workspace, snapshot("B"), lineage("B"), "signature-B"));
        for (var entry : before.entrySet()) {
            assertArrayEquals(entry.getValue(), Files.readAllBytes(workspace.resolve(entry.getKey())));
        }
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(AVAILABLE, loaded.availability());
        assertEquals(snapshot("A"), loaded.snapshot());
        assertNull(loaded.reference());
    }

    @Test
    void stateDirectorySymlinkDoesNotReadOrWriteOutsideWorkspace(@TempDir Path temp) throws Exception {
        Path workspace = Files.createDirectory(temp.resolve("workspace"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Files.writeString(outside.resolve("sentinel"), "untouched");
        Files.createSymbolicLink(directory(workspace), outside);
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(IO, loaded.failure().category());
        assertThrows(ClusterSnapshotLoadException.class,
                () -> publish(workspace, "A"));
        assertEquals("untouched", Files.readString(outside.resolve("sentinel")));
        try (var files = Files.list(outside)) { assertEquals(1, files.count()); }
    }

    @Test
    void referencedSlotSymlinkIsRefused(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        Path current = currentSlot(workspace);
        Path outside = workspace.resolve("outside-state.json");
        Files.move(current, outside);
        Files.createSymbolicLink(current, outside);
        byte[] before = Files.readAllBytes(outside);
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(IO, loaded.failure().category());
        assertArrayEquals(before, Files.readAllBytes(outside));
    }
    @Test
    void realCandidatePathObstructionRetainsBothVersionsAndAllowsRetry(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        publish(workspace, "B");
        var before = committedBytes(workspace);
        Path temp = directory(workspace).resolve("slot.tmp");
        Files.createDirectory(temp);
        Files.writeString(temp.resolve("blocker"), "cannot stage here");
        var failure = assertThrows(ClusterSnapshotLoadException.class, () -> publish(workspace, "C"));
        assertEquals(IO, failure.category());
        assertFalse(failure.committed());
        assertCommittedBytes(before, workspace);
        assertEquals(snapshot("B"), new ClusterStateStore().load(workspace).snapshot());
        Files.delete(temp.resolve("blocker"));
        Files.delete(temp);
        assertTrue(publish(workspace, "C").warnings().isEmpty());
        assertEquals(snapshot("C"), new ClusterStateStore().load(workspace).snapshot());
    }

    @Test
    void unreachableCleanupRemnantNeverBecomesThirdRecoveryCandidate(@TempDir Path workspace) throws Exception {
        var a = publish(workspace, "A");
        var b = publish(workspace, "B");
        byte[] aBytes = Files.readAllBytes(slot(workspace, a.reference().slot()));
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == DELETE_FILE && path.equals(slot(workspace, a.reference().slot()))) {
                throw new IOException("unreachable old slot cleanup blocked");
            }
        });
        var c = store.publish(workspace, snapshot("C"), lineage("C"), "signature-C");
        assertTrue(c.committed());
        assertEquals(1, c.warnings().size());
        assertTrue(c.warnings().getFirst().committed());
        assertArrayEquals(aBytes, Files.readAllBytes(slot(workspace, a.reference().slot())));
        Files.writeString(slot(workspace, b.reference().slot()), "damaged B");
        Files.writeString(slot(workspace, c.reference().slot()), "damaged C");
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertNull(loaded.snapshot(), "An intact but unreferenced A is not recovery evidence");
    }

    @Test
    void secondMirrorFailureStillExposesOneCoherentCommittedContainer(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        Path blocked = directory(workspace).resolve("lineage-view.tmp");
        Files.createDirectory(blocked);
        Files.writeString(blocked.resolve("keep"), "obstruction");
        byte[] oldLineage = Files.readAllBytes(workspace.resolve("cluster-lineage.json"));
        var outcome = publish(workspace, "B");
        assertEquals(1, outcome.warnings().size());
        assertArrayEquals(oldLineage, Files.readAllBytes(workspace.resolve("cluster-lineage.json")));
        assertEquals(snapshot("B"), JSON.readValue(workspace.resolve("cluster-snapshot.json").toFile(),
                io.effective.retrieval.cluster.api.ClusterSnapshot.class));
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(snapshot("B"), loaded.snapshot());
        assertEquals(lineage("B"), loaded.lineage());
        assertEquals("signature-B", loaded.projectionSignature());
    }

    @Test
    void legacyReadIoFailureCannotBecomeAbsent(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        var before = inventory(workspace);
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == READ_LEGACY) { throw new IOException("legacy read denied"); }
        });
        var loaded = store.load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(IO, loaded.failure().category());
        assertInventory(before, workspace);
    }

    @Test
    void stagingSymlinkCannotOverwriteItsTarget(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        Path protectedFile = workspace.resolve("protected.json");
        Files.writeString(protectedFile, "protected bytes");
        Files.createSymbolicLink(directory(workspace).resolve("slot.tmp"), protectedFile);
        var before = committedBytes(workspace);
        assertThrows(ClusterSnapshotLoadException.class, () -> publish(workspace, "B"));
        assertCommittedBytes(before, workspace);
        assertEquals("protected bytes", Files.readString(protectedFile));
    }

}
