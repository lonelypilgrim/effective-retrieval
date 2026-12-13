package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClusterPersistenceTest {

    private final ClusterPersistence persistence = new ClusterPersistence();
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    private static ClusterRecord makeRecord(String id) {
        return new ClusterRecord(
            id, "stable-" + id, "Name " + id,
            List.of("java.class:Foo" + id), List.of(), List.of(),
            Map.of("java.class", 1), List.of(), List.of(), List.of(),
            List.of(), List.of(), "hash-" + id, null, List.of()
        );
    }

    // Test 1: Save and load ClusterSnapshot round-trip
    @Test
    void saveAndLoadRoundTrip(@TempDir Path tempDir) {
        ClusterRecord r1 = makeRecord("c-1");
        ClusterRecord r2 = makeRecord("c-2");

        ClusterMembership m1 = new ClusterMembership("java.class:Fooc-1", "c-1", List.of(), 1.0);
        ClusterMembership m2 = new ClusterMembership("java.class:Fooc-2", "c-2", List.of(), 1.0);

        ClusterSnapshot snapshot = new ClusterSnapshot(
            "cluster-snapshot.v1", "gen-test-1", 2, 2,
            List.of(r1, r2),
            Map.of("java.class:Fooc-1", m1, "java.class:Fooc-2", m2)
        );

        persistence.save(tempDir, snapshot, List.of());
        ClusterSnapshot loaded = persistence.load(tempDir);

        assertEquals("cluster-snapshot.v1", loaded.version());
        assertEquals("gen-test-1", loaded.generationId());
        assertEquals(2, loaded.clusterCount());
        assertEquals(2, loaded.clusters().size());
        // Find first cluster by ID
        boolean foundC1 = loaded.clusters().stream().anyMatch(c -> "c-1".equals(c.id()));
        assertTrue(foundC1, "Should find cluster c-1 after load");

        assertEquals(2, loaded.memberships().size());
        ClusterMembership loadedM1 = loaded.memberships().get("java.class:Fooc-1");
        assertTrue(loadedM1 != null, "Membership for java.class:Fooc-1 should exist");
        assertEquals(1.0, loadedM1.membershipWeight(), 0.0001);
    }

    // Test 2: Lineage entries preserved in separate file
    @Test
    void lineageEntriesWrittenToSeparateFile(@TempDir Path tempDir) throws Exception {
        ClusterRecord r1 = makeRecord("lc-1");
        ClusterSnapshot snapshot = new ClusterSnapshot(
            "cluster-snapshot.v1", "gen-lineage-test", 1, 1,
            List.of(r1), Map.of()
        );

        ClusterLineageEntry stable = new ClusterLineageEntry("old-id", List.of("lc-1"), "STABLE", 0.9);
        ClusterLineageEntry split = new ClusterLineageEntry("old-id-2", List.of("lc-1b"), "SPLIT", 0.4);

        persistence.save(tempDir, snapshot, List.of(stable, split));

        // Lineage file must exist
        Path lineagePath = tempDir.resolve("cluster-lineage.json");
        assertTrue(lineagePath.toFile().exists(), "cluster-lineage.json should exist");

        // Read and verify content
        @SuppressWarnings("unchecked")
        Map<String, Object> lineageJson = mapper.readValue(lineagePath.toFile(), Map.class);
        assertEquals("gen-lineage-test", lineageJson.get("generationId"));
        List<?> entries = (List<?>) lineageJson.get("entries");
        assertEquals(2, entries.size(), "Should have 2 lineage entries");
    }

    // Test 3: Missing snapshot file → throws ClusterSnapshotLoadException
    @Test
    void missingSnapshotFileThrowsException(@TempDir Path tempDir) {
        // Don't save anything — directory is empty
        assertThrows(ClusterSnapshotLoadException.class, () -> persistence.load(tempDir),
                "Loading from empty directory should throw ClusterSnapshotLoadException");
    }
}
