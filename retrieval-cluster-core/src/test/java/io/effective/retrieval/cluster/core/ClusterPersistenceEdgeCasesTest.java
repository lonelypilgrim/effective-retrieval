package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ClusterPersistenceEdgeCasesTest {

    private final ClusterPersistence persistence = new ClusterPersistence();

    // -----------------------------------------------------------------------
    // Test 1: Save and load an empty snapshot (0 clusters, 0 memberships)
    // -----------------------------------------------------------------------
    @Test
    void saveAndLoadEmptySnapshot(@TempDir Path tempDir) {
        ClusterSnapshot snapshot = new ClusterSnapshot(
                "cluster-snapshot.v1", "gen-0", 0, 0,
                List.of(), Map.of());

        persistence.save(tempDir, snapshot, List.of());
        ClusterSnapshot loaded = persistence.load(tempDir);

        assertEquals("cluster-snapshot.v1", loaded.version(),
                "version should be preserved across save/load");
        assertEquals("gen-0", loaded.generationId(),
                "generationId should be preserved across save/load");
        assertEquals(0, loaded.clusterCount(),
                "clusterCount should be 0 for empty snapshot");
        assertTrue(loaded.clusters().isEmpty(),
                "clusters list should be empty for empty snapshot");
        assertTrue(loaded.memberships().isEmpty(),
                "memberships map should be empty for empty snapshot");
    }

    // -----------------------------------------------------------------------
    // Test 2: Corrupt JSON file → throws ClusterSnapshotLoadException
    // -----------------------------------------------------------------------
    @Test
    void corruptJsonThrowsClusterSnapshotLoadException(@TempDir Path tempDir) throws IOException {
        // Write malformed JSON to the snapshot file
        Path snapshotPath = tempDir.resolve("cluster-snapshot.json");
        Files.writeString(snapshotPath, "{ this is not valid json !!!!");

        assertThrows(ClusterSnapshotLoadException.class,
                () -> persistence.load(tempDir),
                "Corrupt JSON should throw ClusterSnapshotLoadException");
    }

    // -----------------------------------------------------------------------
    // Test 3: Missing snapshot file → throws ClusterSnapshotLoadException
    // -----------------------------------------------------------------------
    @Test
    void missingFileThrowsClusterSnapshotLoadException(@TempDir Path tempDir) {
        // tempDir is empty — no cluster-snapshot.json exists
        assertThrows(ClusterSnapshotLoadException.class,
                () -> persistence.load(tempDir),
                "Missing cluster-snapshot.json should throw ClusterSnapshotLoadException");
    }
}
