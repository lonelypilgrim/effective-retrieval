package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T012, US2, FR-007/SC-002) — indexing an unchanged snapshot TWICE through the full
 * persisted clustering path (project → Leiden select → post-process → persist) yields IDENTICAL
 * persisted cluster IDs (zero churn). Depends on the T017 step wiring.
 */
class LeidenZeroChurnTest {

    private static final String GEN = "gen-zero-churn";
    private static final String PRODUCER = "test-producer";

    @Test
    void twiceIndexingAnUnchangedSnapshotProducesIdenticalClusterIds(@TempDir Path workspace) {
        GraphSnapshot snapshot = denseTwoGroupSnapshot();
        ClusteringLinkScope registry = registry();
        // γ pinned in the small-fixture band so two normal clusters form (>= minClusterSize=3).
        ClusteringRuntimeOverrides overrides =
                new ClusteringRuntimeOverrides("leiden", 0.01, null, null, true);

        DefaultClusterIndexingStep step = new DefaultClusterIndexingStep(registry, ClusteringConfig.defaults());

        step.buildAndPersist(snapshot, workspace, overrides, d -> { });
        Map<String, String> firstIds = readArtifactToClusterId(workspace);

        step.buildAndPersist(snapshot, workspace, overrides, d -> { });
        Map<String, String> secondIds = readArtifactToClusterId(workspace);

        assertThat(secondIds)
                .as("re-indexing an unchanged snapshot must yield 0 cluster-ID changes (SC-002)")
                .isEqualTo(firstIds);
        // non-trivial: two real clusters were persisted (covering 8 artifacts), not an empty result
        assertThat(Set.copyOf(firstIds.values())).hasSize(2);
        assertThat(firstIds).hasSize(8);
    }

    private static Map<String, String> readArtifactToClusterId(Path workspace) {
        ClusterSnapshot snapshot = new ClusterPersistence().load(workspace);
        Map<String, String> byArtifact = new TreeMap<>();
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

    private static ClusteringLinkScope registry() {
        // The merge of the single former contribution: java-source owning java.class and declaring
        // calls STRUCTURAL_STRONG.
        return new ClusteringLinkScope(Map.of("calls", LinkTypeTier.STRUCTURAL_STRONG),
                Map.of("java.class", "java-source"));
    }

    /** Two dense 4-class meshes (STRUCTURAL_HIGH calls) joined by one weak cross link. */
    private static GraphSnapshot denseTwoGroupSnapshot() {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        String[] g1 = {"java.class:A", "java.class:B", "java.class:C", "java.class:D"};
        String[] g2 = {"java.class:E", "java.class:F", "java.class:G", "java.class:H"};
        for (String id : g1) {
            artifacts.add(artifact(id));
        }
        for (String id : g2) {
            artifacts.add(artifact(id));
        }
        int linkId = 0;
        linkId = denseMesh(links, g1, linkId);
        linkId = denseMesh(links, g2, linkId);
        // one weak cross link (HEURISTIC → low confidence weight) so the groups stay separable
        links.add(new Link("l-cross", g1[0], g2[0], "calls", Confidence.HEURISTIC, "weak",
                Map.of(), PRODUCER, GEN, List.of(ev())));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    private static int denseMesh(List<Link> links, String[] nodes, int linkId) {
        for (int i = 0; i < nodes.length; i++) {
            for (int j = i + 1; j < nodes.length; j++) {
                links.add(new Link("l-" + (linkId++), nodes[i], nodes[j], "calls", Confidence.EXACT,
                        "dense", Map.of(), PRODUCER, GEN, List.of(ev())));
            }
        }
        return linkId;
    }

    private static Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.class", "root", name, "com.example." + name, "summary", "",
                "Foo.java:1", Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static Evidence ev() {
        return new Evidence(PRODUCER, "source.txt", 1, 1, "", "test evidence", Confidence.EXACT);
    }
}
