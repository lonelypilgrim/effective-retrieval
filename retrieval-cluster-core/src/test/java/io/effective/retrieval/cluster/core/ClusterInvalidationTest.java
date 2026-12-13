package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static io.effective.retrieval.cluster.core.ClusterStateFixtures.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Phase.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Availability.*;
import static org.junit.jupiter.api.Assertions.*;

class ClusterInvalidationTest {
    @Test
    void pristineDisableDoesNotCreateDirectoriesOrWrite(@TempDir Path temp) {
        Path workspace = temp.resolve("absent");
        var store = new ClusterStateStore((phase, path) -> {
            if (List.of(WRITE_FILE, FORCE_FILE, FORCE_DIRECTORY, MOVE_FILE, DELETE_FILE).contains(phase)) {
                fail("Pristine disable must perform no mutation: " + phase);
            }
        });
        var outcome = store.invalidate(workspace);
        assertTrue(outcome.retired());
        assertFalse(outcome.changed());
        assertFalse(Files.exists(workspace));
    }

    @Test
    void repeatedRetiredDisableIsExactNoRewrite(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        assertTrue(new ClusterStateStore().invalidate(workspace).retired());
        var before = inventory(workspace);
        var store = new ClusterStateStore((phase, path) -> {
            if (List.of(WRITE_FILE, FORCE_FILE, FORCE_DIRECTORY, MOVE_FILE, DELETE_FILE).contains(phase)) {
                fail("Already retired must perform no mutation: " + phase);
            }
        });
        assertFalse(store.invalidate(workspace).changed());
        assertInventory(before, workspace);
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(ABSENT, loaded.availability());
        assertTrue(loaded.intentionalReset());
    }

    @Test
    void intentMoveFailureIsFatalBeforeAnyRetirement(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        publish(workspace, "B");
        var before = inventory(workspace);
        AtomicInteger deletes = new AtomicInteger();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == DELETE_FILE) { deletes.incrementAndGet(); }
            if (phase == MOVE_FILE && path.equals(controlPath(workspace))) { throw new IOException("cannot fence"); }
        });
        var failure = assertThrows(ClusterSnapshotLoadException.class, () -> store.invalidate(workspace));
        assertFalse(failure.intentVisible());
        assertFalse(failure.intentDurable());
        assertEquals(0, deletes.get());
        for (var entry : before.entrySet()) {
            assertArrayEquals(entry.getValue(), Files.readAllBytes(workspace.resolve(entry.getKey())), entry.getKey());
        }
        assertEquals(snapshot("B"), new ClusterStateStore().load(workspace).snapshot());
    }

    @Test
    void visibleIntentForceFailureRetriesToRetiredBeforeDeleting(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        publish(workspace, "B");
        var before = inventory(workspace);
        AtomicBoolean visible = new AtomicBoolean();
        AtomicInteger deletes = new AtomicInteger();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == AFTER_INTENT_CONTROL) { visible.set(true); }
            if (phase == DELETE_FILE) { deletes.incrementAndGet(); }
            if (phase == FORCE_DIRECTORY && visible.get()) { throw new IOException("visible intent not forced"); }
        });
        var failure = assertThrows(ClusterSnapshotLoadException.class, () -> store.invalidate(workspace));
        assertTrue(failure.intentVisible());
        assertFalse(failure.intentDurable());
        assertEquals(0, deletes.get());
        assertEquals("INVALIDATING", JSON.readTree(controlPath(workspace).toFile()).path("mode").asText());
        for (var entry : before.entrySet()) {
            if (!entry.getKey().equals("cluster-state/control.json")) {
                assertArrayEquals(entry.getValue(), Files.readAllBytes(workspace.resolve(entry.getKey())), entry.getKey());
            }
        }
        var refused = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, refused.availability());
        assertTrue(refused.pendingInvalidation());
        assertNull(refused.snapshot());

        List<ClusterStateStore.Phase> retryPhases = new ArrayList<>();
        var fresh = new ClusterStateStore((phase, path) -> retryPhases.add(phase));
        assertTrue(fresh.invalidate(workspace).retired());
        assertTrue(retryPhases.indexOf(FORCE_DIRECTORY) >= 0);
        assertTrue(retryPhases.indexOf(FORCE_DIRECTORY) < retryPhases.indexOf(BEFORE_RETIRE),
                "Fresh retry must establish intent durability before retiring any state");
        assertRetiredOnly(workspace);
    }

    @Test
    void blockedRetryOfVisibleIntentStillDeletesNothing(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == AFTER_INTENT_CONTROL) { throw new IOException("stop after rename"); }
        });
        assertThrows(ClusterSnapshotLoadException.class, () -> store.invalidate(workspace));
        var before = inventory(workspace);
        var retry = new ClusterStateStore((phase, path) -> {
            if (phase == FORCE_DIRECTORY) { throw new IOException("still cannot force"); }
            if (phase == DELETE_FILE) { fail("No deletion is allowed without durable intent"); }
        });
        var failure = assertThrows(ClusterSnapshotLoadException.class, () -> retry.invalidate(workspace));
        assertTrue(failure.intentVisible());
        assertFalse(failure.intentDurable());
        assertInventory(before, workspace);
    }

    @Test
    void partialRetirementCannotExposeStillReadablePrior(@TempDir Path workspace) throws Exception {
        var a = publish(workspace, "A");
        var b = publish(workspace, "B");
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_RETIRE && path.equals(slot(workspace, a.reference().slot()))) {
                throw new IOException("prior slot obstructed");
            }
        });
        var outcome = store.invalidate(workspace);
        assertFalse(outcome.retired());
        assertTrue(outcome.intentDurable());
        assertEquals(1, outcome.warnings().size());
        assertTrue(Files.exists(slot(workspace, a.reference().slot())));
        assertFalse(Files.exists(slot(workspace, b.reference().slot())), "Current retired before prior obstruction");
        assertFalse(Files.exists(workspace.resolve("cluster-snapshot.json")));
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertTrue(loaded.pendingInvalidation());
        assertNull(loaded.snapshot());
        assertTrue(new ClusterStateStore().invalidate(workspace).retired());
        assertRetiredOnly(workspace);
    }

    @Test
    void validIntentIsDurableBeforeFirstDelete(@TempDir Path workspace) {
        publish(workspace, "A");
        AtomicBoolean durable = new AtomicBoolean();
        AtomicInteger deleted = new AtomicInteger();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == AFTER_INTENT_DURABLE) { durable.set(true); }
            if (phase == DELETE_FILE) {
                assertTrue(durable.get(), "Retirement must follow directory force");
                deleted.incrementAndGet();
            }
        });
        assertTrue(store.invalidate(workspace).retired());
        assertTrue(deleted.get() > 0);
    }

    @Test
    void failedRetiredControlPublicationKeepsReadFence(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_RETIRED_CONTROL) { throw new IOException("retired rename blocked"); }
        });
        var outcome = store.invalidate(workspace);
        assertFalse(outcome.retired());
        assertTrue(outcome.intentDurable());
        assertEquals(1, outcome.warnings().size());
        assertEquals(UNAVAILABLE, new ClusterStateStore().load(workspace).availability());
        assertTrue(new ClusterStateStore().invalidate(workspace).retired());
        assertRetiredOnly(workspace);
    }

    @Test
    void failedResetPreservesRetiredAuthorityAndSuccessfulResetHasNoPrior(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        publish(workspace, "B");
        new ClusterStateStore().invalidate(workspace);
        byte[] retired = Files.readAllBytes(controlPath(workspace));
        var fail = new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_ACTIVE_CONTROL) { throw new IOException("reset not committed"); }
        });
        assertThrows(ClusterSnapshotLoadException.class,
                () -> fail.publish(workspace, snapshot("C"), lineage("C"), "signature-C"));
        assertArrayEquals(retired, Files.readAllBytes(controlPath(workspace)));
        assertEquals(ABSENT, new ClusterStateStore().load(workspace).availability());
        var reset = publish(workspace, "C");
        assertTrue(reset.intentionalReset());
        assertTrue(JSON.readTree(controlPath(workspace).toFile()).path("previous").isNull());
        Files.writeString(currentSlot(workspace), "damaged reset");
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertNull(loaded.snapshot(), "Retired A/B must never return as reset recovery");
    }

    @Test
    void publishCannotBypassPendingIntent(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        new ClusterStateStore((phase, path) -> {
            if (phase == BEFORE_RETIRE) { throw new IOException("retirement blocked"); }
        }).invalidate(workspace);
        var before = inventory(workspace);
        assertThrows(ClusterSnapshotLoadException.class, () -> publish(workspace, "B"));
        assertInventory(before, workspace);
    }

    @Test
    void corruptControlCanBeExplicitlyRetired(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        Files.writeString(controlPath(workspace), "broken control");
        assertTrue(new ClusterStateStore().invalidate(workspace).retired());
        assertRetiredOnly(workspace);
    }


    @Test
    void retiredRenameFollowedByForceFailureIsTruthfullyAbsent(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        AtomicBoolean retiredVisible = new AtomicBoolean();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == AFTER_RETIRED_CONTROL) { retiredVisible.set(true); }
            if (phase == FORCE_DIRECTORY && retiredVisible.get()) { throw new IOException("retired directory force failed"); }
        });
        var outcome = store.invalidate(workspace);
        assertTrue(outcome.retired(), "The RETIRED rename already replaced INVALIDATING");
        assertTrue(outcome.intentDurable());
        assertEquals(1, outcome.warnings().size());
        assertTrue(outcome.warnings().getFirst().intentDurable());
        assertRetiredOnly(workspace);
    }

    @Test
    void legacyHistoryCanBeIntentionallyRetiredWithDurableNewDirectory(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        AtomicBoolean forcedParent = new AtomicBoolean();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == FORCE_DIRECTORY && path.equals(workspace)) { forcedParent.set(true); }
            if (phase == BEFORE_RETIRE) { assertTrue(forcedParent.get(), "First-created control directory must be durable too"); }
        });
        assertTrue(store.invalidate(workspace).retired());
        assertRetiredOnly(workspace);
    }

    private static void assertRetiredOnly(Path workspace) throws Exception {
        assertEquals("RETIRED", JSON.readTree(controlPath(workspace).toFile()).path("mode").asText());
        assertEquals(List.of("cluster-state/control.json"), inventory(workspace).keySet().stream().toList());
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(ABSENT, loaded.availability());
        assertTrue(loaded.intentionalReset());
    }
}
