package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Public storage regressions: a failed save must not replace coherent history. */
class ClusterPersistenceSafetyTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void failingLineageSerializationPreservesBothCommittedFiles(@TempDir Path workspace) throws IOException {
        ClusterPersistence persistence = new ClusterPersistence();
        ClusterSnapshot previous = snapshot("generation-A", "orders");
        persistence.save(workspace, previous,
                List.of(new ClusterLineageEntry(null, List.of("orders"), "NEW", 0.0)));
        Path snapshotPath = workspace.resolve("cluster-snapshot.json");
        Path lineagePath = workspace.resolve("cluster-lineage.json");
        byte[] previousSnapshotBytes = Files.readAllBytes(snapshotPath);
        byte[] previousLineageBytes = Files.readAllBytes(lineagePath);
        assertEquals(previous, new ClusterPersistence().load(workspace));
        assertEquals("generation-A", mapper.readTree(previousLineageBytes).path("generationId").asText());

        AtomicInteger serializationReads = new AtomicInteger();
        List<ClusterLineageEntry> failingLineage = new AbstractList<>() {
            @Override
            public ClusterLineageEntry get(int index) {
                serializationReads.incrementAndGet();
                throw new IllegalStateException("deterministic lineage serialization failure");
            }

            @Override
            public int size() {
                return 1;
            }
        };

        assertThrows(ClusterSnapshotLoadException.class,
                () -> persistence.save(workspace, snapshot("generation-B", "billing"), failingLineage));
        assertTrue(serializationReads.get() > 0, "The failure must come from reading the lineage candidate");
        assertAll("The writer must preserve the complete prior state after candidate serialization fails",
                () -> assertArrayEquals(previousSnapshotBytes, Files.readAllBytes(snapshotPath),
                        "The original snapshot bytes must survive"),
                () -> assertArrayEquals(previousLineageBytes, Files.readAllBytes(lineagePath),
                        "The original lineage bytes must survive"),
                () -> assertEquals(previous, new ClusterPersistence().load(workspace),
                        "A fresh reader must still see the previous logical snapshot"));
    }

    @Test
    void differentGenerationLegacyPairIsRejected(@TempDir Path workspace) throws IOException {
        writeLegacyPair(workspace, snapshot("generation-A", "orders"), "generation-B");
        assertThrows(ClusterSnapshotLoadException.class, () -> new ClusterPersistence().load(workspace),
                "Snapshot and lineage from different generations are not one readable state");
    }

    @Test
    void legacySnapshotWithoutLineageIsRejected(@TempDir Path workspace) throws IOException {
        mapper.writeValue(workspace.resolve("cluster-snapshot.json").toFile(), snapshot("generation-A", "orders"));
        assertThrows(ClusterSnapshotLoadException.class, () -> new ClusterPersistence().load(workspace),
                "A snapshot alone must not be mistaken for complete history");
    }

    @Test
    void legacyLineageWithoutSnapshotIsRejected(@TempDir Path workspace) throws IOException {
        mapper.writeValue(workspace.resolve("cluster-lineage.json").toFile(),
                Map.of("generationId", "generation-A", "entries", List.of()));
        assertThrows(ClusterSnapshotLoadException.class, () -> new ClusterPersistence().load(workspace));
        assertFalse(Files.exists(workspace.resolve("cluster-snapshot.json")),
                "Reading incomplete history must not manufacture the missing component");
    }

    @Test
    void completeLegacyPairRemainsReadable(@TempDir Path workspace) throws IOException {
        ClusterSnapshot expected = snapshot("generation-A", "orders");
        writeLegacyPair(workspace, expected, "generation-A");
        byte[] snapshotBytes = Files.readAllBytes(workspace.resolve("cluster-snapshot.json"));
        byte[] lineageBytes = Files.readAllBytes(workspace.resolve("cluster-lineage.json"));

        assertEquals(expected, new ClusterPersistence().load(workspace));
        assertAll("A compatible legacy read does not require a rewrite",
                () -> assertArrayEquals(snapshotBytes, Files.readAllBytes(workspace.resolve("cluster-snapshot.json"))),
                () -> assertArrayEquals(lineageBytes, Files.readAllBytes(workspace.resolve("cluster-lineage.json"))));
    }

    @Test
    void completeEmptyLegacyPairIsValid(@TempDir Path workspace) throws IOException {
        ClusterSnapshot expected = new ClusterSnapshot("cluster-snapshot.v1", "generation-empty", 0, 0,
                List.of(), Map.of());
        writeLegacyPair(workspace, expected, "generation-empty");
        assertEquals(expected, new ClusterPersistence().load(workspace),
                "A valid empty clustering is available, unlike incomplete history");
    }

    @Test
    void pristineWorkspaceStillReportsAbsenceWithoutWriting(@TempDir Path workspace) throws IOException {
        assertThrows(ClusterSnapshotLoadException.class, () -> new ClusterPersistence().load(workspace));
        try (var files = Files.list(workspace)) {
            assertEquals(List.of(), files.toList());
        }
    }

    private void writeLegacyPair(Path workspace, ClusterSnapshot snapshot, String lineageGeneration) throws IOException {
        // Write the legacy representation directly so this stays a legacy test after save gains a new format.
        mapper.writeValue(workspace.resolve("cluster-snapshot.json").toFile(), snapshot);
        List<ClusterLineageEntry> entries = snapshot.clusters().stream()
                .map(cluster -> new ClusterLineageEntry(null, List.of(cluster.id()), "NEW", 0.0)).toList();
        mapper.writeValue(workspace.resolve("cluster-lineage.json").toFile(),
                Map.of("generationId", lineageGeneration, "entries", entries));
    }

    private static ClusterSnapshot snapshot(String generation, String name) {
        String member = "java.class:" + name;
        ClusterRecord cluster = new ClusterRecord(name, "stable-" + name, name,
                List.of(member), List.of(), List.of(), Map.of("java.class", 1), List.of(name),
                List.of(), List.of(), List.of(), List.of(), "hash-" + name, generation, List.of());
        return new ClusterSnapshot("cluster-snapshot.v1", generation, 1, 1, List.of(cluster),
                Map.of(member, new ClusterMembership(member, name, List.of(), 1.0)));
    }
}
