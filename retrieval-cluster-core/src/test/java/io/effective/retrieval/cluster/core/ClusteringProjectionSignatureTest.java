package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (rider c, Test 5 / FR-C2 / I1): the projection signature is over the FINAL
 * post-penalty/post-prune WEIGHTED owned-kind adjacency Leiden consumes + the effective config.
 * (a) a confidence change between owned-kind artifacts FLIPS it; (b) a non-owned-kind kind change that
 * flips a cross-stack bonus FLIPS it; (c) a no-effect change does NOT flip it; (d) a config change FLIPS
 * it; (e) an {@code edgePruningThreshold}-only change that prunes an owned edge FLIPS it.
 */
class ClusteringProjectionSignatureTest {

    private static final String GEN = "gen-1";
    private static final String PRODUCER = "test-producer";

    private static Evidence ev() {
        return new Evidence(PRODUCER, "src.txt", 1, 1, "x", "ev", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String kind) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, "com.example." + name, "summary", "", "Foo.java:1",
                Map.of(), PRODUCER, GEN, List.of(ev()));
    }

    private static Link link(String src, String tgt, String type, Confidence c) {
        return new Link(type + "|" + src + "|" + tgt, src, tgt, type, c, "reason", Map.of(), PRODUCER,
                GEN, List.of(ev()));
    }

    private static GraphSnapshot snapshot(List<Artifact> a, List<Link> l) {
        return new GraphSnapshotStore().build(GEN, GEN, a, l);
    }

    private static ClusteringLinkScope crossStackRegistry() {
        // The merge of the two former contributions: java-source owning java.class and spring owning
        // spring.bean, both declaring calls/injects STRUCTURAL_STRONG.
        return new ClusteringLinkScope(
                Map.of("calls", LinkTypeTier.STRUCTURAL_STRONG,
                        "injects", LinkTypeTier.STRUCTURAL_STRONG),
                Map.of("java.class", "java-source", "spring.bean", "spring"));
    }

    private static String sig(GraphSnapshot snapshot, ClusteringLinkScope registry,
            ClusteringConfig config) {
        ClusteringGraph graph = new GraphProjection().project(snapshot, registry, config);
        return ClusteringProjectionSignature.of(graph, config);
    }

    @Test
    void confidenceChangeBetweenOwnedKindArtifactsFlipsSignature() {
        var registry = crossStackRegistry();
        var config = ClusteringConfig.defaults();
        Artifact a = artifact("java.class:A", "java.class");
        Artifact b = artifact("java.class:B", "java.class");
        String exact = sig(snapshot(List.of(a, b),
                List.of(link("java.class:A", "java.class:B", "calls", Confidence.EXACT))), registry, config);
        String inferred = sig(snapshot(List.of(a, b),
                List.of(link("java.class:A", "java.class:B", "calls", Confidence.INFERRED))), registry, config);
        assertThat(exact).isNotEqualTo(inferred);
    }

    @Test
    void nonOwnedKindChangeThatFlipsCrossStackBonusFlipsSignature() {
        var registry = crossStackRegistry();
        var config = ClusteringConfig.defaults();
        Artifact a = artifact("java.class:A", "java.class");
        // Case 1: target is spring.bean (cross-stack bonus applies between java.class and spring.bean).
        Artifact bSpring = artifact("spring.bean:B", "spring.bean");
        String crossStack = sig(snapshot(List.of(a, bSpring),
                List.of(link("java.class:A", "spring.bean:B", "injects", Confidence.INFERRED))), registry, config);
        // Case 2: target is java.class (no cross-stack bonus, same edge id pattern) — the owned-edge
        // weight differs because the cross-stack bonus does NOT fire, so the FINAL adjacency weight changes.
        Artifact bJava = artifact("java.class:B", "java.class");
        String sameStack = sig(snapshot(List.of(a, bJava),
                List.of(link("java.class:A", "java.class:B", "injects", Confidence.INFERRED))), registry, config);
        assertThat(crossStack).isNotEqualTo(sameStack);
    }

    @Test
    void noEffectChangeDoesNotFlipSignature() {
        var registry = crossStackRegistry();
        var config = ClusteringConfig.defaults();
        Artifact a = artifact("java.class:A", "java.class");
        Artifact b = artifact("java.class:B", "java.class");
        Link l = link("java.class:A", "java.class:B", "calls", Confidence.EXACT);
        // A summary-only difference on an artifact does not affect the projection (kinds/links/weights
        // unchanged) → signature stable.
        Artifact aDifferentSummary = new Artifact("java.class:A", "java.class", "root", "A",
                "com.example.A", "DIFFERENT SUMMARY", "", "Foo.java:1", Map.of(), PRODUCER, GEN, List.of(ev()));
        String base = sig(snapshot(List.of(a, b), List.of(l)), registry, config);
        String withSummaryChange = sig(snapshot(List.of(aDifferentSummary, b), List.of(l)), registry, config);
        assertThat(base).isEqualTo(withSummaryChange);
    }

    @Test
    void effectiveConfigChangeFlipsSignature() {
        var registry = crossStackRegistry();
        Artifact a = artifact("java.class:A", "java.class");
        Artifact b = artifact("java.class:B", "java.class");
        Link l = link("java.class:A", "java.class:B", "calls", Confidence.EXACT);
        GraphSnapshot s = snapshot(List.of(a, b), List.of(l));
        String base = sig(s, registry, ClusteringConfig.defaults());
        String gammaChanged = sig(s, registry, ClusteringConfig.defaults().withGamma(0.5));
        assertThat(base).isNotEqualTo(gammaChanged);
    }

    @Test
    void edgePruningThresholdOnlyChangeFlipsSignatureWhenItPrunesAnOwnedEdge() {
        // I1: a weak owned edge present at a low prune threshold disappears at a high one — the FINAL
        // adjacency membership differs, so the signature must flip (proves it sources the post-prune adj).
        var registry = new ClusteringLinkScope(Map.of("weak", LinkTypeTier.WEAK),
                Map.of("java.class", "java-source"));
        Artifact a = artifact("java.class:A", "java.class");
        Artifact b = artifact("java.class:B", "java.class");
        // STRUCTURAL_WEAK × INFERRED yields a small weight; choose thresholds straddling it.
        Link l = link("java.class:A", "java.class:B", "weak", Confidence.INFERRED);
        GraphSnapshot s = snapshot(List.of(a, b), List.of(l));
        ClusteringConfig low = configWithPrune(0.0);
        ClusteringConfig high = configWithPrune(0.99);
        String lowSig = sig(s, registry, low);
        String highSig = sig(s, registry, high);
        assertThat(lowSig).as("a prune-threshold change that drops an owned edge flips the signature")
                .isNotEqualTo(highSig);
    }

    private static ClusteringConfig configWithPrune(double prune) {
        ClusteringConfig d = ClusteringConfig.defaults();
        return new ClusteringConfig(d.enabled(), d.hubDegreeThresholdPercentile(), prune,
                d.crossStackBonus(), d.maxClusterSize(), d.minClusterSize(), d.connectivityThreshold(),
                d.idStabilityJaccardMin(), d.dropUnclusteredOrphans(), d.algorithm(), d.gamma(),
                d.leidenMaxIterations(), d.leidenSeed());
    }
}
