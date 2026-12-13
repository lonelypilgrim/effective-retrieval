package io.effective.retrieval.cluster.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ClusterRecordSerializationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    @Test
    void roundTripClusterRecordAllFieldsPopulated() throws Exception {
        ClusterRecord original = new ClusterRecord(
                "cluster-1",
                "stable-key-1",
                "PrimaryName",
                List.of("art-1", "art-2"),
                List.of("bridge-1"),
                List.of("entry-1"),
                Map.of("java.class", 3, "spring.bean", 1),
                List.of("term-a", "term-b"),
                List.of("users", "orders"),
                List.of("/api/v1/**"),
                List.of("cluster-2"),
                List.of("diag-1"),
                "hash-abc",
                "gen-001",
                List.of("risk-high")
        );

        String json = MAPPER.writeValueAsString(original);
        ClusterRecord restored = MAPPER.readValue(json, ClusterRecord.class);

        assertEquals(original.id(), restored.id());
        assertEquals(original.stableKey(), restored.stableKey());
        assertEquals(original.primaryName(), restored.primaryName());
        assertEquals(original.memberArtifactIds(), restored.memberArtifactIds());
        assertEquals(original.bridgeArtifactIds(), restored.bridgeArtifactIds());
        assertEquals(original.entrypointArtifactIds(), restored.entrypointArtifactIds());
        assertEquals(original.artifactKindCounts(), restored.artifactKindCounts());
        assertEquals(original.topTerms(), restored.topTerms());
        assertEquals(original.tableNames(), restored.tableNames());
        assertEquals(original.urlPatterns(), restored.urlPatterns());
        assertEquals(original.neighborClusterIds(), restored.neighborClusterIds());
        assertEquals(original.diagnostics(), restored.diagnostics());
        assertEquals(original.memberHash(), restored.memberHash());
        assertEquals(original.generationId(), restored.generationId());
        assertEquals(original.riskTags(), restored.riskTags());
    }

    @Test
    void roundTripClusterRecordNullStableKeyAndEmptyLists() throws Exception {
        ClusterRecord original = new ClusterRecord(
                "cluster-null",
                null,
                "NullKeyCluster",
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "hash-xyz",
                "gen-002",
                List.of()
        );

        String json = MAPPER.writeValueAsString(original);
        ClusterRecord restored = MAPPER.readValue(json, ClusterRecord.class);

        assertNull(restored.stableKey());
        assertEquals(List.of(), restored.memberArtifactIds());
        assertEquals(List.of(), restored.bridgeArtifactIds());
        assertEquals(List.of(), restored.entrypointArtifactIds());
        assertEquals(Map.of(), restored.artifactKindCounts());
        assertEquals(List.of(), restored.topTerms());
        assertEquals(List.of(), restored.tableNames());
        assertEquals(List.of(), restored.urlPatterns());
        assertEquals(List.of(), restored.neighborClusterIds());
        assertEquals(List.of(), restored.diagnostics());
        assertEquals(List.of(), restored.riskTags());
    }

    @Test
    void roundTripClusterMembershipEmptySecondaryIds() throws Exception {
        ClusterMembership original = new ClusterMembership(
                "artifact-1",
                "cluster-1",
                List.of(),
                0.95
        );

        String json = MAPPER.writeValueAsString(original);
        ClusterMembership restored = MAPPER.readValue(json, ClusterMembership.class);

        assertEquals(original.artifactId(), restored.artifactId());
        assertEquals(original.primaryClusterId(), restored.primaryClusterId());
        assertEquals(original.secondaryClusterIds(), restored.secondaryClusterIds());
        assertEquals(original.membershipWeight(), restored.membershipWeight(), 0.001);
    }

    @Test
    void roundTripClusterSnapshotAllFieldsPreserved() throws Exception {
        ClusterRecord record = new ClusterRecord(
                "c-1", "sk-1", "Cluster One",
                List.of("a-1"), List.of(), List.of(),
                Map.of("java.class", 1),
                List.of("term"), List.of(), List.of(),
                List.of(), List.of(),
                "hash-1", "gen-1", List.of()
        );
        ClusterMembership membership = new ClusterMembership(
                "a-1", "c-1", List.of("c-2"), 1.0
        );
        ClusterSnapshot original = new ClusterSnapshot(
                "cluster-snapshot.v1",
                "gen-1",
                1,
                1,
                List.of(record),
                Map.of("a-1", membership)
        );

        String json = MAPPER.writeValueAsString(original);
        ClusterSnapshot restored = MAPPER.readValue(json, ClusterSnapshot.class);

        assertEquals(original.version(), restored.version());
        assertEquals(original.generationId(), restored.generationId());
        assertEquals(original.clusterCount(), restored.clusterCount());
        assertEquals(original.artifactCount(), restored.artifactCount());
        assertEquals(original.clusters().size(), restored.clusters().size());
        assertEquals(original.clusters().get(0).id(), restored.clusters().get(0).id());
        assertEquals(original.memberships().size(), restored.memberships().size());
        assertEquals(original.memberships().get("a-1").primaryClusterId(),
                restored.memberships().get("a-1").primaryClusterId());
        assertEquals(original.memberships().get("a-1").secondaryClusterIds(),
                restored.memberships().get("a-1").secondaryClusterIds());
    }
}
