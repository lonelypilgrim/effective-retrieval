package io.effective.retrieval.tests.chain;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusteringConfig;
import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.cluster.core.ClusteringRuntimeOverrides;
import io.effective.retrieval.cluster.core.DefaultClusterIndexingStep;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T010, US1, SC-008) — multi-plugin cross-stack spine integration. The engineered spine
 * {@code struts.action → spring.bean → java.class → mybatis.statement → db.table} is given edge weights
 * dense enough (CROSS_STACK + extra intra-spine mesh links) to form one community, with
 * {@code minClusterSize} pinned so a 5-member community survives. At a pinned representative γ the whole
 * spine lands in a single cluster, driven through the production projection → Leiden select →
 * post-process → persist path.
 *
 * <p>NOTE: re-verify this holds at the frozen default γ once T020 freezes
 * {@code ClusteringConfig.DEFAULT_GAMMA} from the OpenMRS calibration sweep.
 */
class LeidenChainFixtureClusteringIT {

    private static final String GEN = "gen-chain-it";
    private static final String PRODUCER = "chain-it";

    // The cross-stack spine, in order.
    private static final String ACTION = "struts.action:/save";
    private static final String BEAN = "spring.bean:saveService";
    private static final String CLAZZ = "java.class:SaveServiceImpl";
    private static final String STMT = "mybatis.statement:SaveMapper.insert";
    private static final String TABLE = "db.table:patient";
    private static final List<String> SPINE = List.of(ACTION, BEAN, CLAZZ, STMT, TABLE);

    @Test
    void crossStackSpineLandsInOneClusterAtPinnedGamma(@TempDir Path workspace) {
        GraphSnapshot snapshot = spineSnapshot();
        // minClusterSize pinned to 5 (base config) so the 5-member spine survives orphan handling as a
        // real cluster rather than being dropped; γ pinned in this small fixture's working band.
        DefaultClusterIndexingStep step = new DefaultClusterIndexingStep(spineRegistry(),
                new ClusteringConfig(true, 0.98, 0.10, 0.15, 200, 5, 0.30, 0.65, true,
                        "leiden", 0.005, 10, 42L));

        ClusteringRuntimeOverrides overrides =
                new ClusteringRuntimeOverrides("leiden", 0.005, null, null, true);
        step.buildAndPersist(snapshot, workspace, overrides, d -> { });

        ClusterSnapshot result = new ClusterPersistence().load(workspace);

        // every spine artifact is clustered, and they all share ONE cluster id
        Map<String, String> idByArtifact = artifactToClusterId(result);
        assertThat(idByArtifact.keySet()).containsAll(SPINE);
        String spineCluster = idByArtifact.get(ACTION);
        for (String artifact : SPINE) {
            assertThat(idByArtifact.get(artifact))
                    .as("spine artifact %s must share the spine cluster", artifact)
                    .isEqualTo(spineCluster);
        }
        // and the cluster actually contains all five spine members
        ClusterRecord spineRecord = result.clusters().stream()
                .filter(c -> c.id().equals(spineCluster)).findFirst().orElseThrow();
        assertThat(spineRecord.memberArtifactIds()).containsAll(SPINE);
    }

    private static Map<String, String> artifactToClusterId(ClusterSnapshot snapshot) {
        Map<String, String> byArtifact = new java.util.TreeMap<>();
        for (ClusterRecord cluster : snapshot.clusters()) {
            for (String member : cluster.memberArtifactIds()) {
                byArtifact.put(member, cluster.id());
            }
        }
        for (Map.Entry<String, ClusterMembership> e : snapshot.memberships().entrySet()) {
            byArtifact.putIfAbsent(e.getKey(), e.getValue().primaryClusterId());
        }
        return byArtifact;
    }

    /**
     * Scope owning the five spine kinds, all link types weighted CROSS_STACK / STRUCTURAL_STRONG.
     *
     * <p>Feature 371: this fixture deliberately does NOT use the frozen production scope. Its spine
     * exercises link types (`handles`, `wires`, `invokes`) and the `db.table` kind that the frozen
     * baseline does not carry, so `ClusteringLinkScope.frozen()` would project an empty graph and the
     * cross-stack assertion below would pass while testing nothing. One plugin per kind, so the
     * cross-stack bonus applies between adjacent spine kinds — the same topology as before.
     */
    private static ClusteringLinkScope spineRegistry() {
        return new ClusteringLinkScope(
                Map.of("handles", LinkTypeTier.CROSS_STACK,
                        "wires", LinkTypeTier.CROSS_STACK,
                        "implements", LinkTypeTier.STRUCTURAL_STRONG,
                        "invokes", LinkTypeTier.CROSS_STACK,
                        "reads", LinkTypeTier.DATA_ACCESS),
                Map.of("struts.action", "struts",
                        "spring.bean", "spring",
                        "java.class", "java",
                        "mybatis.statement", "mybatis",
                        "db.table", "db"));
    }

    private static GraphSnapshot spineSnapshot() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(ACTION, "struts.action"));
        artifacts.add(artifact(BEAN, "spring.bean"));
        artifacts.add(artifact(CLAZZ, "java.class"));
        artifacts.add(artifact(STMT, "mybatis.statement"));
        artifacts.add(artifact(TABLE, "db.table"));

        List<Link> links = new ArrayList<>();
        // adjacent spine links (each strongly weighted via its owning plugin)
        links.add(link("l0", ACTION, BEAN, "handles", Confidence.EXACT));
        links.add(link("l1", BEAN, CLAZZ, "wires", Confidence.EXACT));
        links.add(link("l2", CLAZZ, STMT, "invokes", Confidence.EXACT));
        links.add(link("l3", STMT, TABLE, "reads", Confidence.EXACT));
        // extra cohesion links so the spine is a dense community, not a fragile path (each link is
        // owned by the source kind's plugin so it gets a real weight).
        links.add(link("l4", ACTION, CLAZZ, "handles", Confidence.EXACT));
        links.add(link("l5", BEAN, STMT, "wires", Confidence.EXACT));
        links.add(link("l6", CLAZZ, TABLE, "implements", Confidence.EXACT));
        links.add(link("l7", ACTION, STMT, "handles", Confidence.EXACT));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    private static Artifact artifact(String id, String kind) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, "com.example." + name.replaceAll("[^a-zA-Z0-9]", "_"),
                "summary", "", "Foo:1", Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static Link link(String id, String src, String tgt, String kind, Confidence conf) {
        return new Link(id, src, tgt, kind, conf, "reason", Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static Evidence ev() {
        return new Evidence(PRODUCER, "source.txt", 1, 1, "", "test evidence", Confidence.EXACT);
    }
}
