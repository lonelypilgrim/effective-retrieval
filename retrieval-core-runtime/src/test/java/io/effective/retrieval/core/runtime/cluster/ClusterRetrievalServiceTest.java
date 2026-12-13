package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.cluster.ClusterIdentity;
import io.effective.retrieval.core.api.model.cluster.ClusterLineageEdge;
import io.effective.retrieval.core.api.model.cluster.ClusterListItem;
import io.effective.retrieval.core.api.model.cluster.ClusterMemberItem;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.cluster.ClusterSummary;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClusterRetrievalServiceTest {

    private static final String GEN = "gen-1";

    // ----- US1 — cluster_for_artifact -----

    @Test
    void clusterForArtifactResolvesIdentityAndSummary() {
        ClusterRecord cluster = clusterRecord("c-orders", "Orders", List.of("java.class:Order"),
                List.of(), List.of(), Map.of("java.class", 3, "spring.bean", 1),
                List.of("order"), List.of(), List.of(), List.of("c-customers"), List.of(), List.of("highRisk"));
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(
                List.of(cluster),
                List.of(new ClusterMembership("java.class:Order", "c-orders", List.of(), 1.0)),
                false, FakeClusterSnapshotService.Mode.MEMBERSHIP_ONLY);

        ClusterPacket result = service().clusterForArtifact(snap, GEN, lookup(Map.of()),
                ClusterForArtifactRequest.of("java.class:Order"), List.of());

        assertThat(result.cluster()).isNotNull();
        assertThat(result.cluster().id()).isEqualTo("c-orders");
        assertThat(result.cluster().algorithm()).isEqualTo("wcc");
        assertThat(result.cluster().size()).isEqualTo(1);
        assertThat(result.cluster().dominantKind()).isEqualTo("java.class");
        assertThat(result.cluster().primaryName()).isEqualTo("Orders");
        assertThat(result.cluster().generation()).isEqualTo(GEN);
        assertThat(result.summary()).isNotNull();
        assertThat(result.summary().dominantKinds()).extracting(KindCount::kind, KindCount::count)
                .containsExactly(tuple("java.class", 3), tuple("spring.bean", 1));
        assertThat(result.responseConfidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void unclusteredArtifactInIndexYieldsNotClusteredDiagnostic() {
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(), List.of(), false,
                FakeClusterSnapshotService.Mode.MEMBERSHIP_ONLY);
        // artifact exists in index but is not part of any cluster
        Artifact existing = artifact("java.class:Singleton");

        ClusterPacket result = service().clusterForArtifact(snap, GEN, lookup(Map.of("java.class:Singleton", existing)),
                ClusterForArtifactRequest.of("java.class:Singleton"), List.of());

        assertThat(result.cluster()).isNull();
        assertThat(codes(result)).containsExactly("clustering.artifact_not_clustered");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void unknownArtifactYieldsNotFoundDiagnostic() {
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(), List.of(), false,
                FakeClusterSnapshotService.Mode.MEMBERSHIP_ONLY);

        ClusterPacket result = service().clusterForArtifact(snap, GEN, lookup(Map.of()),
                ClusterForArtifactRequest.of("java.class:Missing"), List.of());

        assertThat(result.cluster()).isNull();
        assertThat(codes(result)).containsExactly("clustering.artifact_not_found");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void nullClusterServiceYieldsNotIndexedEnvelope() {
        ClusterPacket result = service().clusterForArtifact(null, GEN, lookup(Map.of()),
                ClusterForArtifactRequest.of("java.class:Anything"), List.of());

        assertThat(result.cluster()).isNull();
        assertThat(codes(result)).containsExactly("clustering.not_indexed");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(result.generation()).isEqualTo("not-indexed");
    }

    // ----- US2 — describe_cluster -----

    @Test
    void describeClusterResolvesIdentityMembersAndLineage() {
        ClusterRecord c1 = clusterRecord("c1", "Orders", List.of("java.class:Order", "java.class:Cart"),
                List.of(), List.of("java.class:Order"), Map.of("java.class", 2),
                List.of(), List.of(), List.of(), List.of("c2"), List.of(), List.of());
        ClusterRecord c2 = clusterRecord("c2", "Customers", List.of("java.class:Customer"),
                List.of(), List.of(), Map.of("java.class", 1),
                List.of(), List.of(), List.of(), List.of("c1"), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c1, c2), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);
        Artifact order = artifact("java.class:Order");
        Artifact cart = artifact("java.class:Cart");

        ClusterPacket result = service().describeCluster(snap,
                GEN, lookup(Map.of("java.class:Order", order, "java.class:Cart", cart)),
                DescribeClusterRequest.of("c1"), List.of());

        assertThat(result.cluster().id()).isEqualTo("c1");
        assertThat(result.members()).extracting(ClusterMemberItem::artifactId)
                .containsExactly("java.class:Cart", "java.class:Order"); // sorted ASC per FR-014
        assertThat(result.members().get(0).kind()).isEqualTo("java.class");
        assertThat(result.lineage()).hasSize(1);
        ClusterLineageEdge edge = result.lineage().get(0);
        assertThat(edge.neighborClusterId()).isEqualTo("c2");
        // Neighbor summary populated with 056 precomputed data (size + dominantKind + algorithm).
        assertThat(edge.neighborSummary().id()).isEqualTo("c2");
        assertThat(edge.neighborSummary().algorithm()).isEqualTo("wcc");
        assertThat(edge.neighborSummary().size()).isEqualTo(1);
        assertThat(edge.neighborSummary().dominantKind()).isEqualTo("java.class");
        assertThat(edge.neighborSummary().primaryName()).isEqualTo("Customers");
        // Envelope evidence carries each surfaced member's Artifact.evidence() (FR-015).
        assertThat(result.evidence()).hasSize(2);
        assertThat(result.evidence()).extracting(io.effective.retrieval.core.api.model.Evidence::producer)
                .containsOnly("test-producer");
        assertThat(result.evidence()).extracting(io.effective.retrieval.core.api.model.Evidence::reason)
                .containsOnly("primary");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void unknownClusterIdYieldsClusterNotFound() {
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(), List.of(), false,
                FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("missing"), List.of());

        assertThat(result.cluster()).isNull();
        assertThat(codes(result)).containsExactly("clustering.cluster_not_found");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void membersAndLineageOrderingIsDeterministic() {
        ClusterRecord c = clusterRecord("c", "X", List.of("z:1", "a:1", "m:1"),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
                List.of("c-z", "c-a", "c-m"), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c"), List.of());

        assertThat(result.members()).extracting(ClusterMemberItem::artifactId)
                .containsExactly("a:1", "m:1", "z:1"); // member id ASC
        assertThat(result.lineage()).extracting(ClusterLineageEdge::neighborClusterId)
                .containsExactly("c-a", "c-m", "c-z"); // neighbor id ASC, no direction
    }

    @Test
    void missingLineageNeighborIsRecordedNotDropped() {
        ClusterRecord c = clusterRecord("c", "X", List.of(),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
                List.of("c-ghost"), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c"), List.of());

        assertThat(result.lineage()).hasSize(1);
        assertThat(result.lineage().get(0).neighborClusterId()).isEqualTo("c-ghost");
        assertThat(result.lineage().get(0).neighborSummary()).isNull();
    }

    @Test
    void clusterRecordDiagnosticsAreSurfacedAsRecordNoteEntries() {
        ClusterRecord c = clusterRecord("c", "X", List.of(), List.of(), List.of(), Map.of(),
                List.of(), List.of(), List.of(), List.of(), List.of("oversized cluster", "noisy hub"), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c"), List.of());

        List<Diagnostic> notes = result.diagnostics().stream()
                .filter(d -> d.code().equals("clustering.record_note")).toList();
        assertThat(notes).hasSize(2);
        assertThat(notes).extracting(Diagnostic::message).containsExactly("oversized cluster", "noisy hub");
        assertThat(notes).allSatisfy(d -> assertThat(d.affectedArtifactIds()).containsExactly("c"));
        assertThat(notes).allSatisfy(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO));
    }

    // ----- US3 — list_clusters -----

    @Test
    void listClustersFirstPageOrderedSizeDescThenIdAsc() {
        ClusterRecord small = clusterRecord("c-small", "S", List.of("a:1"),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        ClusterRecord big = clusterRecord("c-big", "B", List.of("a:1", "b:1", "c:1"),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        ClusterRecord mid = clusterRecord("c-mid", "M", List.of("a:1", "b:1"),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(small, big, mid),
                List.of(), false, FakeClusterSnapshotService.Mode.LIST_CLUSTERS);

        ClusterPacket result = service().listClusters(snap, GEN, ListClustersRequest.defaults(), List.of());

        assertThat(result.clusters()).extracting(ClusterListItem::clusterId)
                .containsExactly("c-big", "c-mid", "c-small");
        assertThat(result.totalClusterCount()).isEqualTo(3);
        assertThat(result.nextCursor()).isNull();
        assertThat(result.responseConfidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void listClustersCursorReissueReturnsNextPageWithNoOverlapNoGap() {
        List<ClusterRecord> clusters = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            clusters.add(clusterRecord("c-" + i, "P", List.of("m:" + i),
                    List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()));
        }
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(clusters, List.of(),
                false, FakeClusterSnapshotService.Mode.LIST_CLUSTERS);
        ClusterRetrievalService service = service();

        ClusterPacket page1 = service.listClusters(snap, GEN, ListClustersRequest.defaults().withMaxResults(2), List.of());
        // Equal-size clusters → fallback to cluster id ASC ordering: c-0, c-1.
        assertThat(page1.clusters()).extracting(ClusterListItem::clusterId).containsExactly("c-0", "c-1");
        assertThat(page1.nextCursor()).isNotNull();

        ClusterPacket page2 = service.listClusters(snap, GEN, ListClustersRequest.defaults().withMaxResults(2)
                .withCursor(page1.nextCursor()), List.of());
        assertThat(page2.clusters()).extracting(ClusterListItem::clusterId).containsExactly("c-2", "c-3");
        assertThat(page2.nextCursor()).isNotNull();

        ClusterPacket page3 = service.listClusters(snap, GEN, ListClustersRequest.defaults().withMaxResults(2)
                .withCursor(page2.nextCursor()), List.of());
        assertThat(page3.clusters()).extracting(ClusterListItem::clusterId).containsExactly("c-4");
        assertThat(page3.nextCursor()).isNull();

        List<String> allIds = new ArrayList<>();
        page1.clusters().forEach(c -> allIds.add(c.clusterId()));
        page2.clusters().forEach(c -> allIds.add(c.clusterId()));
        page3.clusters().forEach(c -> allIds.add(c.clusterId()));
        assertThat(allIds).hasSize(5).doesNotHaveDuplicates();
    }

    @Test
    void listClustersStaleCursorResetsWithDiagnostic() {
        ClusterRecord c = clusterRecord("c", "X", List.of("m:0"), List.of(), List.of(), Map.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.LIST_CLUSTERS);
        // cursor encoding from a different generation
        String stale = java.util.Base64.getEncoder().encodeToString("other-gen|1".getBytes());

        ClusterPacket result = service().listClusters(snap,
                GEN, ListClustersRequest.defaults().withCursor(stale), List.of());

        // exactly one diagnostic, the stale cursor; reset to first page; INFERRED confidence
        assertThat(codes(result)).containsExactly("clustering.stale_cursor");
        assertThat(result.clusters()).extracting(ClusterListItem::clusterId).containsExactly("c");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void listClustersInvalidCursorResetsWithDiagnostic() {
        ClusterRecord c = clusterRecord("c", "X", List.of("m:0"), List.of(), List.of(), Map.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.LIST_CLUSTERS);

        ClusterPacket result = service().listClusters(snap,
                GEN, ListClustersRequest.defaults().withCursor("not-base64!!!"), List.of());

        assertThat(codes(result)).containsExactly("clustering.invalid_cursor");
        assertThat(result.clusters()).extracting(ClusterListItem::clusterId).containsExactly("c");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    // ----- US4 — bounds, truncation, follow-ups -----

    @Test
    void maxMembersCapEmitsContinueMembersFollowup() {
        List<String> ids = List.of("m:0", "m:1", "m:2", "m:3", "m:4");
        ClusterRecord c = clusterRecord("c", "X", ids,
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c").withMaxMembers(2), List.of());

        assertThat(result.members()).hasSize(2);
        StructureTruncation t = result.truncation().stream()
                .filter(x -> x.scope().equals("members")).findFirst().orElseThrow();
        assertThat(t.limit()).isEqualTo(2);
        assertThat(t.omitted()).isEqualTo(3);
        assertThat(t.followupHandle().kind()).isEqualTo("CONTINUE_MEMBERS");
        assertThat(t.followupHandle().params()).containsEntry("clusterId", "c")
                .containsEntry("offset", 2).containsEntry("maxMembers", 5);
        assertThat(codes(result)).contains("clustering.truncated");
    }

    @Test
    void maxLineageNeighborsCapEmitsExpandLineageFollowup() {
        List<String> neighbors = List.of("c-a", "c-b", "c-c", "c-d");
        ClusterRecord c = clusterRecord("c", "X", List.of(),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
                neighbors, List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c").withMaxLineageNeighbors(2), List.of());

        assertThat(result.lineage()).hasSize(2);
        StructureTruncation t = result.truncation().stream()
                .filter(x -> x.scope().equals("lineage")).findFirst().orElseThrow();
        assertThat(t.omitted()).isEqualTo(2);
        assertThat(t.followupHandle().kind()).isEqualTo("EXPAND_LINEAGE");
        assertThat(t.followupHandle().params()).containsEntry("clusterId", "c")
                .containsEntry("offset", 2).containsEntry("maxLineageNeighbors", 4);
    }

    @Test
    void continueMembersHandleReissuedReturnsOmittedMembers() {
        List<String> ids = List.of("m:0", "m:1", "m:2", "m:3", "m:4");
        ClusterRecord c = clusterRecord("c", "X", ids,
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);
        ClusterRetrievalService service = service();

        ClusterPacket first = service.describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c").withMaxMembers(2), List.of());
        int offset = (int) first.truncation().get(0).followupHandle().params().get("offset");
        int totalCap = (int) first.truncation().get(0).followupHandle().params().get("maxMembers");

        ClusterPacket reissue = service.describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c").withMaxMembers(totalCap).withMembersOffset(offset), List.of());

        assertThat(reissue.members()).extracting(ClusterMemberItem::artifactId)
                .containsExactly("m:2", "m:3", "m:4");
    }

    @Test
    void expandLineageHandleReissuedReturnsOmittedNeighbors() {
        List<String> neighbors = List.of("c-a", "c-b", "c-c", "c-d");
        ClusterRecord c = clusterRecord("c", "X", List.of(),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
                neighbors, List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);
        ClusterRetrievalService service = service();

        ClusterPacket first = service.describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c").withMaxLineageNeighbors(2), List.of());
        int offset = (int) first.truncation().get(0).followupHandle().params().get("offset");
        int totalCap = (int) first.truncation().get(0).followupHandle().params().get("maxLineageNeighbors");

        ClusterPacket reissue = service.describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c").withMaxLineageNeighbors(totalCap).withLineageOffset(offset),
                List.of());

        assertThat(reissue.lineage()).extracting(ClusterLineageEdge::neighborClusterId)
                .containsExactly("c-c", "c-d");
    }

    @Test
    void tinyResponseSizeRetainsClusterIdentityWithResponseTruncation() {
        ClusterRecord c = clusterRecord("c-big", "X",
                List.of("m:0", "m:1", "m:2"), List.of(), List.of(), Map.of(),
                List.of(), List.of(), List.of(), List.of("c-n1", "c-n2"), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c-big").withMaxResponseSize(1), List.of());

        assertThat(result.cluster()).isNotNull();
        assertThat(result.cluster().id()).isEqualTo("c-big");
        assertThat(result.truncation()).extracting(StructureTruncation::scope).contains("response");
        assertThat(codes(result)).contains("clustering.truncated");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void generousResponseSizeYieldsNoResponseTruncation() {
        ClusterRecord c = clusterRecord("c", "X", List.of("m:0"),
                List.of(), List.of(), Map.of("java.class", 1), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                false, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c"), List.of());

        assertThat(result.truncation()).extracting(StructureTruncation::scope).doesNotContain("response");
    }

    // ----- US5 — degradation -----

    @Test
    void freshnessDiagnosticsAreSurfaced() {
        ClusterRecord c = clusterRecord("c", "X", List.of(),
                List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        FakeClusterSnapshotService snap = new FakeClusterSnapshotService(List.of(c), List.of(),
                true, FakeClusterSnapshotService.Mode.DESCRIBE_CLUSTER);
        Diagnostic stale = new Diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                "stale", List.of(), null, List.of(), "reindex", GEN, "core-runtime");

        ClusterPacket result = service().describeCluster(snap, GEN, lookup(Map.of()),
                DescribeClusterRequest.of("c"), List.of(stale));

        assertThat(codes(result)).contains("retrieval.stale_generation");
        assertThat(result.cluster()).isNotNull();  // structure still returned when available
    }

    // ----- helpers -----

    private static ClusterRetrievalService service() {
        return new ClusterRetrievalService();
    }

    private static ClusterRecord clusterRecord(String id, String name, List<String> members,
                                               List<String> bridges, List<String> entrypoints,
                                               Map<String, Integer> kindCounts, List<String> topTerms,
                                               List<String> tableNames, List<String> urlPatterns,
                                               List<String> neighborIds, List<String> diagnostics,
                                               List<String> riskTags) {
        return new ClusterRecord(id, id, name, members, bridges, entrypoints, kindCounts, topTerms,
                tableNames, urlPatterns, neighborIds, diagnostics, "hash-" + id, GEN, riskTags);
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "mod", name, id, "summary", "", "src/" + name + ".java",
                Map.of(), "test-producer", GEN,
                List.of(new Evidence("test-producer", "src/" + name + ".java", 1, 2,
                        "snippet", "primary", Confidence.EXACT)));
    }

    private static Function<String, Optional<Artifact>> lookup(Map<String, Artifact> map) {
        return id -> Optional.ofNullable(map.get(id));
    }

    private static List<String> codes(ClusterPacket packet) {
        return packet.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static org.assertj.core.groups.Tuple tuple(Object... values) {
        return org.assertj.core.groups.Tuple.tuple(values);
    }
}
