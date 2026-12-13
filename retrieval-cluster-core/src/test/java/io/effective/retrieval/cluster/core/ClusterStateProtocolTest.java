package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static io.effective.retrieval.cluster.core.ClusterStateFixtures.*;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Category.*;
import static io.effective.retrieval.cluster.core.ClusterStateStore.Availability.*;
import static org.junit.jupiter.api.Assertions.*;

class ClusterStateProtocolTest {
    @ParameterizedTest
    @CsvSource({"missing,false", "null,false", "missing,true", "null,true"})
    void missingPrimaryIdentityCannotAuthorizeCommittedMembership(String damage, boolean hasPrior,
                                                                 @TempDir Path workspace) throws Exception {
        if (hasPrior) { publish(workspace, "A"); }
        publish(workspace, "B");
        Path current = currentSlot(workspace);
        ObjectNode value = (ObjectNode) JSON.readTree(current.toFile());
        ObjectNode membership = (ObjectNode) value.path("snapshot").path("memberships").path("java.class:B");
        if (damage.equals("missing")) { membership.remove("primaryClusterId"); }
        else { membership.putNull("primaryClusterId"); }
        write(current, value);
        var damaged = inventory(workspace);

        var loaded = new ClusterStateStore().load(workspace);

        assertEquals(hasPrior ? RECOVERED : UNAVAILABLE, loaded.availability());
        if (hasPrior) {
            assertEquals(snapshot("A"), loaded.snapshot());
            assertEquals(lineage("A"), loaded.lineage());
        } else {
            assertEquals(CORRUPT, loaded.failure().category());
            assertNull(loaded.snapshot());
        }
        assertInventory(damaged, workspace);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "null"})
    void legacyMembershipRequiresPrimaryIdentity(String damage, @TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        Path snapshot = workspace.resolve("cluster-snapshot.json");
        ObjectNode value = (ObjectNode) JSON.readTree(snapshot.toFile());
        ObjectNode membership = (ObjectNode) value.path("memberships").path("java.class:A");
        if (damage.equals("missing")) { membership.remove("primaryClusterId"); }
        else { membership.putNull("primaryClusterId"); }
        write(snapshot, value);
        var damaged = inventory(workspace);

        var loaded = new ClusterStateStore().load(workspace);

        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(CORRUPT, loaded.failure().category());
        assertNull(loaded.snapshot());
        assertInventory(damaged, workspace);
    }

    @Test
    void absentReadDoesNotCreateWorkspace(@TempDir Path temp) {
        Path workspace = temp.resolve("not-created");
        var loaded = new ClusterStateStore().load(workspace);
        assertAll(() -> assertEquals(ABSENT, loaded.availability()),
                () -> assertNull(loaded.failure()), () -> assertNull(loaded.snapshot()),
                () -> assertFalse(loaded.intentionalReset()), () -> assertFalse(Files.exists(workspace)));
    }

    @Test
    void legacyHasNoTransactionOrReuseSignatureAndIsNotRewritten(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        var before = inventory(workspace);
        var loaded = new ClusterStateStore().load(workspace);
        assertAll(() -> assertEquals(AVAILABLE, loaded.availability()),
                () -> assertEquals(snapshot("A"), loaded.snapshot()),
                () -> assertEquals(lineage("A"), loaded.lineage()),
                () -> assertNull(loaded.reference()), () -> assertNull(loaded.projectionSignature()));
        assertInventory(before, workspace);
    }

    @Test
    void publicationBindsSnapshotLineageAndSignatureToOneIdentity(@TempDir Path workspace) throws Exception {
        var committed = publish(workspace, "A");
        var loaded = new ClusterStateStore().load(workspace);
        assertAll(() -> assertTrue(committed.committed()), () -> assertTrue(committed.warnings().isEmpty()),
                () -> assertEquals(AVAILABLE, loaded.availability()),
                () -> assertEquals(snapshot("A"), loaded.snapshot()),
                () -> assertEquals(lineage("A"), loaded.lineage()),
                () -> assertEquals("signature-A", loaded.projectionSignature()),
                () -> assertEquals(committed.reference(), loaded.reference()));
        var container = JSON.readTree(currentSlot(workspace).toFile());
        assertEquals(committed.reference().publicationId(), container.path("publicationId").asText());
        assertEquals(JSON.valueToTree(snapshot("A")), container.path("snapshot"));
        assertEquals(JSON.valueToTree(lineage("A")), container.path("lineage").path("entries"));
    }

    @Test
    void validEmptyStateIsAvailable(@TempDir Path workspace) {
        var empty = new ClusterSnapshot("cluster-snapshot.v1", GENERATION, 0, 0, List.of(), Map.of());
        new ClusterStateStore().publish(workspace, empty, List.of(), "empty-signature");
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(AVAILABLE, loaded.availability());
        assertEquals(empty, loaded.snapshot());
        assertEquals(List.of(), loaded.lineage());
    }

    @Test
    void corruptedCurrentRecoversOnlyTheVerifiedPrior(@TempDir Path workspace) throws Exception {
        var first = publish(workspace, "A");
        publish(workspace, "B");
        Files.writeString(currentSlot(workspace), "{ truncated");
        var recovered = new ClusterStateStore().load(workspace);
        assertAll(() -> assertEquals(RECOVERED, recovered.availability()),
                () -> assertEquals(snapshot("A"), recovered.snapshot()),
                () -> assertEquals(lineage("A"), recovered.lineage()),
                () -> assertEquals("signature-A", recovered.projectionSignature()),
                () -> assertEquals(first.reference(), recovered.reference()));
    }

    @Test
    void sameGraphGenerationDoesNotAuthorizeWrongPublication(@TempDir Path workspace) throws Exception {
        write(slot(workspace, 0), state("A", ID_A));
        write(slot(workspace, 1), state("C", ID_C));
        write(controlPath(workspace), control(1, ID_B, reference(0, ID_A)));
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(RECOVERED, loaded.availability());
        assertEquals(snapshot("A"), loaded.snapshot());
        assertEquals(ID_A, loaded.reference().publicationId());
    }

    @Test
    void noVerifiedSlotNeverFallsBackToNamedViews(@TempDir Path workspace) throws Exception {
        legacy(workspace, "C");
        write(slot(workspace, 0), state("A", ID_A));
        write(controlPath(workspace), control(0, ID_B, null));
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(CORRUPT, loaded.failure().category());
        assertNull(loaded.snapshot());
    }

    @ParameterizedTest
    @ValueSource(strings = {"slot-0.json", "slot.tmp", "control.tmp"})
    void orphanCandidatesAreIncompleteNeverPromoted(String filename, @TempDir Path workspace) throws Exception {
        write(directory(workspace).resolve(filename), state("C", ID_C));
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(INCOMPLETE, loaded.failure().category());
        assertNull(loaded.snapshot());
    }

    @Test
    void corruptControlRefusesEvenWhenLegacyAndAllSlotsAreReadable(@TempDir Path workspace) throws Exception {
        legacy(workspace, "C");
        write(slot(workspace, 0), state("A", ID_A));
        Files.writeString(controlPath(workspace), "{broken");
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(CORRUPT, loaded.failure().category());
    }

    @ParameterizedTest
    @ValueSource(strings = {"clusters", "memberships", "generationId", "version", "clusterCount", "artifactCount"})
    void missingRequiredLegacyFieldsDoNotNormalizeToValidEmpty(String field, @TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        ObjectNode snapshot = (ObjectNode) JSON.readTree(workspace.resolve("cluster-snapshot.json").toFile());
        snapshot.remove(field);
        write(workspace.resolve("cluster-snapshot.json"), snapshot);
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability(), field);
        assertEquals(CORRUPT, loaded.failure().category(), field);
    }

    @ParameterizedTest
    @ValueSource(strings = {"clusters", "memberships"})
    void nullRequiredCollectionsAreNotNormalizedAway(String field, @TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        ObjectNode snapshot = (ObjectNode) JSON.readTree(workspace.resolve("cluster-snapshot.json").toFile());
        snapshot.putNull(field);
        write(workspace.resolve("cluster-snapshot.json"), snapshot);
        assertEquals(CORRUPT, new ClusterStateStore().load(workspace).failure().category());
    }

    @Test
    void malformedLineageStructureRejectsOtherwiseValidSnapshot(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        Files.writeString(workspace.resolve("cluster-lineage.json"), "{\"generationId\":\"same-graph-generation\",\"entries\":null}");
        assertEquals(CORRUPT, new ClusterStateStore().load(workspace).failure().category());
    }

    @Test
    void unsupportedFormatIsDistinctFromCorruptStructure(@TempDir Path workspace) throws Exception {
        ObjectNode next = state("A", ID_A);
        next.put("version", "cluster-state.v999");
        write(slot(workspace, 0), next);
        write(controlPath(workspace), control(0, ID_A, null));
        assertEquals(INCOMPATIBLE, new ClusterStateStore().load(workspace).failure().category());
        ObjectNode control = control(0, ID_A, null);
        control.put("version", "cluster-control.v999");
        write(controlPath(workspace), control);
        assertEquals(INCOMPATIBLE, new ClusterStateStore().load(workspace).failure().category());
    }

    @Test
    void legacyBootstrapRetainsOriginalHistoryForRecovery(@TempDir Path workspace) throws Exception {
        legacy(workspace, "A");
        publish(workspace, "B");
        Files.writeString(currentSlot(workspace), "broken B");
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(RECOVERED, loaded.availability());
        assertEquals(snapshot("A"), loaded.snapshot());
        assertEquals(lineage("A"), loaded.lineage());
        assertNull(loaded.projectionSignature());
    }

    @Test
    void repairKeepsRecoveredVersionRatherThanDamagedCurrent(@TempDir Path workspace) throws Exception {
        var a = publish(workspace, "A");
        publish(workspace, "B");
        Files.writeString(currentSlot(workspace), "broken B");
        publish(workspace, "C");
        var control = JSON.readTree(controlPath(workspace).toFile());
        assertEquals(a.reference().publicationId(), control.path("previous").path("publicationId").asText());
        Files.writeString(currentSlot(workspace), "broken C");
        assertEquals(snapshot("A"), new ClusterStateStore().load(workspace).snapshot());
    }

    @Test
    void repeatedPublicationHasFixedStorageBoundAndOnlyImmediatePriorRecovery(@TempDir Path workspace) throws Exception {
        for (int i = 0; i < 12; i++) { publish(workspace, "version-" + i); }
        try (var files = Files.list(directory(workspace))) {
            var names = files.map(p -> p.getFileName().toString()).toList();
            assertTrue(names.stream().allMatch(n -> List.of("control.json", "slot-0.json", "slot-1.json", "slot-2.json").contains(n)));
            assertTrue(names.size() <= 4);
        }
        Files.writeString(currentSlot(workspace), "broken latest");
        assertEquals(snapshot("version-10"), new ClusterStateStore().load(workspace).snapshot());
    }

    @Test
    void referencesCannotSmugglePathsOrDuplicateSlots(@TempDir Path workspace) throws Exception {
        write(slot(workspace, 0), state("A", ID_A));
        ObjectNode control = control(0, ID_A, reference(0, ID_B));
        write(controlPath(workspace), control);
        assertEquals(CORRUPT, new ClusterStateStore().load(workspace).failure().category());
        control = control(0, ID_A, null);
        ((ObjectNode) control.path("current")).put("path", "../outside.json");
        write(controlPath(workspace), control);
        assertEquals(CORRUPT, new ClusterStateStore().load(workspace).failure().category());
    }
    @ParameterizedTest
    @ValueSource(strings = {"null-current", "string-slot", "negative-slot", "outside-slot", "bad-uuid", "duplicate-id", "unknown-mode", "extra-field"})
    void malformedControlCannotAuthorizeAnySlot(String defect, @TempDir Path workspace) throws Exception {
        legacy(workspace, "C");
        write(slot(workspace, 0), state("A", ID_A));
        write(slot(workspace, 1), state("B", ID_B));
        ObjectNode control = control(0, ID_A, reference(1, ID_B));
        switch (defect) {
            case "null-current" -> control.putNull("current");
            case "string-slot" -> ((ObjectNode) control.path("current")).put("slot", "0");
            case "negative-slot" -> ((ObjectNode) control.path("current")).put("slot", -1);
            case "outside-slot" -> ((ObjectNode) control.path("current")).put("slot", 3);
            case "bad-uuid" -> ((ObjectNode) control.path("current")).put("publicationId", "A");
            case "duplicate-id" -> ((ObjectNode) control.path("previous")).put("publicationId", ID_A);
            case "unknown-mode" -> control.put("mode", "ACTIVATING");
            case "extra-field" -> control.put("fallbackPath", "cluster-snapshot.json");
            default -> throw new AssertionError(defect);
        }
        write(controlPath(workspace), control);
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, loaded.availability());
        assertEquals(CORRUPT, loaded.failure().category());
        assertNull(loaded.snapshot(), "Invalid control cannot fall through to valid legacy or slots");
    }

    @ParameterizedTest
    @ValueSource(strings = {"memberArtifactIds", "artifactKindCounts", "secondaryClusterIds", "newIds"})
    void nestedNullCollectionsAreRejectedBeforeRecordNormalization(String field, @TempDir Path workspace) throws Exception {
        ObjectNode value = state("A", ID_A);
        switch (field) {
            case "memberArtifactIds", "artifactKindCounts" ->
                    ((ObjectNode) value.path("snapshot").path("clusters").get(0)).putNull(field);
            case "secondaryClusterIds" ->
                    ((ObjectNode) value.path("snapshot").path("memberships").path("java.class:A")).putNull(field);
            case "newIds" -> ((ObjectNode) value.path("lineage").path("entries").get(0)).putNull(field);
            default -> throw new AssertionError(field);
        }
        write(slot(workspace, 0), value);
        write(controlPath(workspace), control(0, ID_A, null));
        assertEquals(CORRUPT, new ClusterStateStore().load(workspace).failure().category());
    }

    @Test
    void missingCurrentSlotRecoversPriorButMissingBothIsUnavailable(@TempDir Path workspace) throws Exception {
        var a = publish(workspace, "A");
        var b = publish(workspace, "B");
        Files.delete(slot(workspace, b.reference().slot()));
        var recovered = new ClusterStateStore().load(workspace);
        assertEquals(RECOVERED, recovered.availability());
        assertEquals(snapshot("A"), recovered.snapshot());
        Files.delete(slot(workspace, a.reference().slot()));
        var unavailable = new ClusterStateStore().load(workspace);
        assertEquals(UNAVAILABLE, unavailable.availability());
        assertEquals(ABSENT_COMPONENT, unavailable.failure().category());
        assertNull(unavailable.snapshot());
    }

    @Test
    void retiredControlNeverResurrectsLeftoverLegacyOrSlots(@TempDir Path workspace) throws Exception {
        publish(workspace, "A");
        new ClusterStateStore().invalidate(workspace);
        byte[] retired = Files.readAllBytes(controlPath(workspace));
        legacy(workspace, "B");
        write(slot(workspace, 2), state("C", ID_C));
        var loaded = new ClusterStateStore().load(workspace);
        assertEquals(ABSENT, loaded.availability());
        assertTrue(loaded.intentionalReset());
        assertNull(loaded.snapshot());
        assertFalse(new ClusterStateStore().invalidate(workspace).changed());
        assertArrayEquals(retired, Files.readAllBytes(controlPath(workspace)));
        var reset = publish(workspace, "D");
        assertTrue(reset.intentionalReset());
        assertTrue(JSON.readTree(controlPath(workspace).toFile()).path("previous").isNull());
        Files.writeString(currentSlot(workspace), "damaged reset");
        assertEquals(UNAVAILABLE, new ClusterStateStore().load(workspace).availability());
    }

}
