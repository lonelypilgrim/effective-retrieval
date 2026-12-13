package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static io.effective.retrieval.cluster.core.ClusterStateFixtures.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Phase.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Availability.*;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Operation.*;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Category.*;
import static org.junit.jupiter.api.Assertions.*;

class ClusterPendingResetTest {
    @ParameterizedTest
    @ValueSource(strings = {"absent", "active", "legacy", "retired", "corrupt", "unreadable"})
    void nonpendingResetRefusesWithoutMutation(String state, @TempDir Path workspace) throws Exception {
        switch (state) {
            case "absent" -> { }
            case "legacy" -> legacy(workspace, "A");
            default -> publish(workspace, "A");
        }
        if (state.equals("retired")) { new ClusterStateStore().invalidate(workspace); }
        if (state.equals("corrupt")) { Files.writeString(controlPath(workspace), "broken control"); }
        var before = inventory(workspace);
        AtomicInteger mutations = new AtomicInteger();
        var store = new ClusterStateStore((phase, path) -> {
            if (Set.of(WRITE_FILE, MOVE_FILE, DELETE_FILE, FORCE_FILE, FORCE_DIRECTORY).contains(phase)) {
                mutations.incrementAndGet();
            }
            if (state.equals("unreadable") && phase == READ_CONTROL) { throw new IOException("unreadable"); }
        });

        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> store.resetPending(workspace, snapshot("B"), lineage("B"), "signature-B"));

        assertEquals(PUBLISH, failure.operation());
        assertEquals(INCOMPLETE, failure.category());
        assertFalse(failure.committed());
        assertEquals(0, mutations.get());
        assertInventory(before, workspace);
    }

    @Test
    void successfulResetNeverExposesRetiredAndForcesOldDataBeforeStaging(@TempDir Path workspace) throws Exception {
        pending(workspace);
        Set<String> modes = new HashSet<>();
        Set<Path> retirementForces = new HashSet<>();
        AtomicBoolean retiring = new AtomicBoolean();
        AtomicInteger stages = new AtomicInteger();
        var store = new ClusterStateStore((phase, path) -> {
            String mode = JSON.readTree(controlPath(workspace).toFile()).path("mode").asText();
            modes.add(mode);
            assertNotEquals("RETIRED", mode, "enabled reset never advertises absence between commits");
            if (phase == AFTER_INTENT_DURABLE) { retiring.set(true); }
            if (phase == FORCE_DIRECTORY && retiring.get()) { retirementForces.add(path); }
            if (phase == BEFORE_STAGE) {
                stages.incrementAndGet();
                assertTrue(retirementForces.contains(workspace));
                assertTrue(retirementForces.contains(directory(workspace)));
                assertEquals("INVALIDATING", mode);
            }
        });

        var result = store.resetPending(workspace, snapshot("C"), lineage("C"), "signature-C");

        assertTrue(result.committed());
        assertTrue(result.intentionalReset());
        assertTrue(result.warnings().isEmpty());
        assertEquals(1, stages.get());
        assertEquals(Set.of("INVALIDATING", "ACTIVE"), modes);
        assertEquals(snapshot("C"), new ClusterStateStore().load(workspace).snapshot());
        assertTrue(JSON.readTree(controlPath(workspace).toFile()).path("previous").isNull());
        assertOnlyCurrentSlot(workspace, result.reference().slot());
    }

    @Test
    void retirementForceFailureRetainsIntentAndNeverStages(@TempDir Path workspace) throws Exception {
        pending(workspace);
        byte[] intent = Files.readAllBytes(controlPath(workspace));
        AtomicBoolean retiring = new AtomicBoolean();
        AtomicInteger stages = new AtomicInteger();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == AFTER_INTENT_DURABLE) { retiring.set(true); }
            if (phase == BEFORE_STAGE) { stages.incrementAndGet(); }
            if (phase == FORCE_DIRECTORY && retiring.get()) { throw new IOException("retirement force"); }
        });

        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> store.resetPending(workspace, snapshot("C"), lineage("C"), "signature-C"));

        assertEquals(INVALIDATE, failure.operation());
        assertTrue(failure.intentDurable());
        assertTrue(failure.intentVisible());
        assertFalse(failure.committed());
        assertEquals(0, stages.get());
        assertArrayEquals(intent, Files.readAllBytes(controlPath(workspace)));
        assertEquals(UNAVAILABLE, new ClusterStateStore().load(workspace).availability());
    }

    @Test
    void retryRemovesStagedSlotFromInterruptedPendingReset(@TempDir Path workspace) throws Exception {
        pending(workspace);
        var failing = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_ACTIVE_CONTROL) { throw new IOException("not committed"); }
        });
        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> failing.resetPending(workspace, snapshot("C"), lineage("C"), "signature-C"));
        assertEquals(PUBLISH, failure.operation());
        assertTrue(failure.intentVisible());
        assertTrue(failure.intentDurable());
        assertTrue(Files.isRegularFile(slot(workspace, 0)), "candidate exists but remains fenced");
        assertTrue(new ClusterStateStore().load(workspace).pendingInvalidation());

        var repaired = new ClusterStateStore().resetPending(workspace, snapshot("D"), lineage("D"), "signature-D");

        assertOnlyCurrentSlot(workspace, repaired.reference().slot());
        assertEquals(snapshot("D"), new ClusterStateStore().load(workspace).snapshot());
        assertEquals(lineage("D"), new ClusterStateStore().load(workspace).lineage());
    }

    static void pending(Path workspace) {
        publish(workspace, "A");
        publish(workspace, "B");
        var blocked = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_RETIRE) { throw new IOException("leave durable intent"); }
        }).invalidate(workspace);
        assertTrue(blocked.intentDurable());
        assertFalse(blocked.retired());
        assertTrue(new ClusterStateStore().load(workspace).pendingInvalidation());
    }

    private static void assertOnlyCurrentSlot(Path workspace, int slot) throws IOException {
        try (var files = Files.list(directory(workspace))) {
            assertEquals(Set.of("control.json", "slot-" + slot + ".json"),
                    files.map(path -> path.getFileName().toString()).collect(java.util.stream.Collectors.toSet()));
        }
    }
}
