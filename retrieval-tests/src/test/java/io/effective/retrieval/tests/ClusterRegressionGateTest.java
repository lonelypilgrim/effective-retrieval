package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 203 (T015, US3, FR-008/FR-009) — the fast deterministic clustering regression gate.
 * Indexes {@link ClusterRegressionGateFixture} (two disconnected three-method mutual-call chains)
 * with clustering enabled at the default Leiden seed (42) and asserts the five FR-008 invariants with
 * EXACT assertions. The pinned constants below were measured once on the fixture (FR-009) and would
 * fail the build on empty/non-deterministic/drifted output.
 *
 * <p><b>Orphan derivation (D7)</b>: {@code calls} edges connect java.methods and every owned-kind
 * artifact (class/method/field/constructor) is a Leiden node; sub-{@code minClusterSize} components are
 * dropped (default {@code dropUnclusteredOrphans=true}). So
 * {@code orphanCount = ownedKindArtifacts - ClusterSnapshot.artifactCount()} (the dropped difference).
 */
class ClusterRegressionGateTest {

    // ---- measured 2026-06-12 on ClusterRegressionGateFixture (seed 42); pinned per FR-009 ----
    private static final int EXPECTED_CLUSTER_COUNT = 2;
    private static final int EXPECTED_CLUSTER_SIZE = 3;            // each component = 3 mutually-calling methods
    private static final int EXPECTED_OWNED_KIND_ARTIFACTS = 8;    // 2 classes + 6 methods
    private static final int EXPECTED_CLUSTERED_ARTIFACTS = 6;     // 2 clusters x 3 methods
    private static final int EXPECTED_ORPHAN_COUNT = 2;            // the 2 class declarations
    private static final double EXPECTED_ORPHAN_RATE = 2.0 / 8.0;  // orphanCount / ownedKindArtifacts

    /** Owned Java artifact kinds (mirror of JavaClusteringContribution.ownedArtifactKinds()). */
    private static final Set<String> JAVA_OWNED_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation",
            "java.method", "java.constructor", "java.field", "java.enum_constant",
            "java.record_component", "java.annotation_member");

    @Test
    void clusterMetricsMatchPinnedBoundsOnTheFixture(@TempDir Path projectRoot) throws IOException {
        ClusterSnapshot snapshot = indexWithClustering(projectRoot);

        // (i) clusters non-empty (FR-008(i) — non-empty IS the invariant under test).
        assertThat(snapshot.clusters()).isNotEmpty();
        // (ii) cluster count pinned.
        assertThat(snapshot.clusterCount()).isEqualTo(EXPECTED_CLUSTER_COUNT);
        assertThat(snapshot.clusters()).hasSize(EXPECTED_CLUSTER_COUNT);
        // (iii) each cluster size pinned.
        assertThat(snapshot.clusters())
                .allSatisfy(c -> assertThat(c.memberArtifactIds()).hasSize(EXPECTED_CLUSTER_SIZE));
        // (v) orphan count + rate (D7 count-difference derivation).
        long ownedKindArtifacts = countOwnedKindArtifacts(projectRoot);
        assertThat(ownedKindArtifacts).isEqualTo(EXPECTED_OWNED_KIND_ARTIFACTS);
        assertThat(snapshot.artifactCount()).isEqualTo(EXPECTED_CLUSTERED_ARTIFACTS);
        long orphanCount = ownedKindArtifacts - snapshot.artifactCount();
        assertThat(orphanCount).isEqualTo(EXPECTED_ORPHAN_COUNT);
        assertThat((double) orphanCount / ownedKindArtifacts).isEqualTo(EXPECTED_ORPHAN_RATE);
    }

    @Test
    void reindexIsDeterministicAtSeed42(@TempDir Path firstRoot, @TempDir Path secondRoot)
            throws IOException {
        ClusterSnapshot first = indexWithClustering(firstRoot);
        ClusterSnapshot second = indexWithClustering(secondRoot);

        // (iv) reindex determinism — full ClusterSnapshot equality after normalizing the only
        // per-run-varying field (generationId) on the snapshot AND each ClusterRecord (D6).
        assertThat(normalize(second)).isEqualTo(normalize(first));
    }

    // ===== helpers =====

    private static ClusterSnapshot indexWithClustering(Path projectRoot) throws IOException {
        ClusterRegressionGateFixture.write(projectRoot);
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n");
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);
        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot)))
                .as("clustering enabled must persist a snapshot")
                .isTrue();
        return new ClusterPersistence().load(IndexingCoordinator.workspacePath(projectRoot));
    }

    private static long countOwnedKindArtifacts(Path projectRoot) {
        GraphSnapshot graph = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        long count = 0;
        for (Artifact artifact : graph.artifacts()) {
            if (JAVA_OWNED_KINDS.contains(artifact.kind())) {
                count++;
            }
        }
        return count;
    }

    /** Normalizes generationId to a constant on the snapshot and every record so two runs compare equal. */
    private static ClusterSnapshot normalize(ClusterSnapshot snapshot) {
        List<ClusterRecord> records = snapshot.clusters().stream()
                .map(r -> new ClusterRecord(r.id(), r.stableKey(), r.primaryName(), r.memberArtifactIds(),
                        r.bridgeArtifactIds(), r.entrypointArtifactIds(), r.artifactKindCounts(),
                        r.topTerms(), r.tableNames(), r.urlPatterns(), r.neighborClusterIds(),
                        r.diagnostics(), r.memberHash(), "GEN", r.riskTags()))
                .toList();
        return new ClusterSnapshot(snapshot.version(), "GEN", snapshot.clusterCount(),
                snapshot.artifactCount(), records, snapshot.memberships());
    }
}
