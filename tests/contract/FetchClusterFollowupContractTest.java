package contract;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 059 — cross-feature contract: when {@code describe_artifact_structure}
 * (058) is called on a clustered subject, the envelope's
 * {@code followupHandles} gains exactly one {@code FETCH_CLUSTER} entry whose
 * params are re-issuable verbatim against {@code cluster_for_artifact} (059).
 * Verifies the deterministic round-trip the navigation chain depends on.
 */
class FetchClusterFollowupContractTest {

    @Test
    void clusteredSubjectYieldsFetchClusterReissuableAgainstClusterForArtifact() {
        String artifactId = "spring.bean:OrderRepo";
        GraphSnapshot graph = singleArtifactSnapshot(artifactId);
        ClusterSnapshotService cluster = stubCluster(
                Map.of(artifactId, new ClusterMembership(artifactId, "c-orders", List.of(), 1.0)));
        ArtifactStructureService service =
                new ArtifactStructureService(new StructureProviderRegistry(List.of()));

        ArtifactStructure result = service.describe(graph, StructureRequest.of(artifactId), List.of(), cluster);

        List<StructureFollowup> fetchClusters = result.followupHandles().stream()
                .filter(f -> f.kind().equals("FETCH_CLUSTER")).toList();
        assertThat(fetchClusters).hasSize(1);
        Map<String, Object> params = fetchClusters.get(0).params();
        assertThat(params).containsEntry("artifactId", artifactId);

        // The handle's params must re-issue deterministically against
        // ClusterForArtifactRequest — the artifactId carries through unchanged.
        ClusterForArtifactRequest reissue =
                new ClusterForArtifactRequest((String) params.get("artifactId"), 0);
        assertThat(reissue.artifactId()).isEqualTo(artifactId);
    }

    @Test
    void unclusteredAndNullClusterServiceBothYieldNoFetchCluster() {
        String artifactId = "spring.bean:Lonely";
        GraphSnapshot graph = singleArtifactSnapshot(artifactId);
        ClusterSnapshotService empty = stubCluster(Map.of());
        ArtifactStructureService service =
                new ArtifactStructureService(new StructureProviderRegistry(List.of()));

        ArtifactStructure withEmpty = service.describe(graph, StructureRequest.of(artifactId), List.of(), empty);
        ArtifactStructure withNull = service.describe(graph, StructureRequest.of(artifactId), List.of(),
                (ClusterSnapshotService) null);
        ArtifactStructure threeArg = service.describe(graph, StructureRequest.of(artifactId), List.of());

        assertThat(withEmpty.followupHandles()).noneMatch(f -> f.kind().equals("FETCH_CLUSTER"));
        assertThat(withNull.followupHandles()).noneMatch(f -> f.kind().equals("FETCH_CLUSTER"));
        assertThat(threeArg.followupHandles()).noneMatch(f -> f.kind().equals("FETCH_CLUSTER"));
    }

    private static ClusterSnapshotService stubCluster(Map<String, ClusterMembership> memberships) {
        return new ClusterSnapshotService() {
            @Override public Optional<ClusterRecord> findById(String clusterId) { return Optional.empty(); }
            @Override public Optional<ClusterMembership> membershipFor(String artifactId) {
                return Optional.ofNullable(memberships.get(artifactId));
            }
            @Override public List<ClusterRecord> all() { return List.of(); }
            @Override public boolean isStale() { return false; }
        };
    }

    private static GraphSnapshot singleArtifactSnapshot(String artifactId) {
        String[] split = artifactId.split(":");
        Artifact a = new Artifact(artifactId, split[0], "mod", split[1], artifactId, "summary", "", "src/F.java",
                Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "src/F.java", 1, 1, "s", "primary", Confidence.EXACT)));
        Map<String, Artifact> arts = new LinkedHashMap<>();
        arts.put(artifactId, a);
        return new SingleArtifactSnapshot(arts);
    }

    private static final class SingleArtifactSnapshot implements GraphSnapshot {
        private final Map<String, Artifact> arts;

        SingleArtifactSnapshot(Map<String, Artifact> arts) { this.arts = arts; }

        @Override public String schemaVersion() { return "graph-snapshot.v1"; }
        @Override public String artifactGenerationId() { return "gen-1"; }
        @Override public String graphGenerationId() { return "gen-1"; }
        @Override public long artifactCount() { return arts.size(); }
        @Override public long linkCount() { return 0; }
        @Override public Optional<Artifact> artifact(String id) {
            return Optional.ofNullable(id == null ? null : arts.get(id));
        }
        @Override public boolean exists(String id) { return id != null && arts.containsKey(id); }
        @Override public Iterable<Artifact> artifacts() { return arts.values(); }
        @Override public Iterable<String> neighborsOut(String id) { return List.of(); }
        @Override public Iterable<String> neighborsIn(String id) { return List.of(); }
        @Override public Iterable<Link> linksFrom(String id) { return Collections.emptyList(); }
        @Override public Iterable<Link> linksTo(String id) { return Collections.emptyList(); }
        @Override public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("linksUnboundedScan must not be called (FR-004)");
        }
    }
}
