package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ClusterSnapshotBuilderTest {

    private final ClusterSnapshotBuilder builder = new ClusterSnapshotBuilder();

    private ClusterRecord record(String id, int memberCount) {
        List<String> members = new java.util.ArrayList<>();
        for (int i = 0; i < memberCount; i++) members.add("artifact-" + i);
        return new ClusterRecord(id, null, "Name", members, List.of(), List.of(),
                Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                null, "gen-1", List.of());
    }

    @Test
    void versionIsAlwaysV1() {
        ClusterSnapshot snapshot = builder.build(List.of(), Map.of(), "gen-1");

        assertEquals("cluster-snapshot.v1", snapshot.version());
    }

    @Test
    void generationIdIsPreserved() {
        ClusterSnapshot snapshot = builder.build(List.of(), Map.of(), "gen-abc-123");

        assertEquals("gen-abc-123", snapshot.generationId());
    }

    @Test
    void clusterCountMatchesList() {
        List<ClusterRecord> clusters = List.of(record("c1", 3), record("c2", 5), record("c3", 2));
        ClusterSnapshot snapshot = builder.build(clusters, Map.of(), "gen-1");

        assertEquals(3, snapshot.clusterCount());
        assertEquals(3, snapshot.clusters().size());
    }

    @Test
    void artifactCountMatchesMembershipsMapSize() {
        Map<String, ClusterMembership> memberships = Map.of(
                "a1", new ClusterMembership("a1", "c1", List.of(), 1.0),
                "a2", new ClusterMembership("a2", "c1", List.of(), 0.9),
                "a3", new ClusterMembership("a3", "c2", List.of(), 1.0)
        );
        ClusterSnapshot snapshot = builder.build(List.of(record("c1", 2), record("c2", 1)),
                memberships, "gen-1");

        assertEquals(3, snapshot.artifactCount());
    }

    @Test
    void membershipsMapIsPreserved() {
        Map<String, ClusterMembership> memberships = Map.of(
                "x1", new ClusterMembership("x1", "c1", List.of(), 1.0)
        );
        ClusterSnapshot snapshot = builder.build(List.of(record("c1", 1)), memberships, "gen-2");

        assertEquals(memberships, snapshot.memberships());
    }

    @Test
    void emptyClustersProduceZeroCountsAndPreservesGenerationId() {
        ClusterSnapshot snapshot = builder.build(List.of(), Map.of(), "gen-empty");

        assertEquals(0, snapshot.clusterCount());
        assertEquals(0, snapshot.artifactCount());
        assertEquals("cluster-snapshot.v1", snapshot.version());
        assertEquals("gen-empty", snapshot.generationId());
        assertTrue(snapshot.clusters().isEmpty());
        assertTrue(snapshot.memberships().isEmpty());
    }
}
