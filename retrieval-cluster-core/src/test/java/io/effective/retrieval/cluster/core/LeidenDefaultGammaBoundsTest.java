package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.core.api.model.Diagnostic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T021, US4, SC-004/SC-009) — guards the SC-004 cluster-size band and the SC-009
 * orphan-drop fraction bound against the FROZEN default γ ({@link ClusteringConfig#DEFAULT_GAMMA},
 * read as a named symbol so a regressed/refrozen γ fails CI). Asserted on a REPRESENTATIVE LARGE
 * SYNTHETIC OpenMRS-shaped fixture (~60 dense communities of varied size + a handful of sub-min
 * stragglers + weak bridges), since a full OpenMRS run is impractical in unit scope. The calibration
 * harness (T019) records the corresponding aggregate evidence on the real corpus.
 */
class LeidenDefaultGammaBoundsTest {

    private static final String GEN = "gen-bounds";

    @Test
    void defaultGammaLandsP50InBandWithCappedLargestAndRareSplit() {
        Fixture fixture = largeSyntheticFixture();
        ClusteringConfig config = ClusteringConfig.defaults().withGamma(ClusteringConfig.DEFAULT_GAMMA);

        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(fixture.graph, config);
        ClusterPostProcessor.Result result = new ClusterPostProcessor().process(
                assignment, fixture.graph, config, fixture.kinds, null, GEN, d -> { });

        List<Integer> sizes = new ArrayList<>();
        int largest = 0;
        int splitFired = 0;
        for (ClusterRecord cluster : result.clusters()) {
            int size = cluster.memberArtifactIds().size();
            sizes.add(size);
            largest = Math.max(largest, size);
            if (size >= config.maxClusterSize()) {
                splitFired++;
            }
        }
        Collections.sort(sizes);

        // SC-004: median (p50) cluster size in the 10–50 target band
        int p50 = percentile(sizes, 50);
        assertThat(p50).as("p50 cluster size must land in the 10–50 band at the default γ")
                .isBetween(10, 50);

        // SC-004: largest cluster strictly below the configured maxClusterSize cap
        assertThat(largest).as("largest cluster must be below maxClusterSize")
                .isLessThan(config.maxClusterSize());

        // SC-004: oversize-split safety cap fires for < 5% of clusters
        double splitFireFraction = (double) splitFired / result.clusters().size();
        assertThat(splitFireFraction).as("splitOversized must fire for < 5%% of clusters")
                .isLessThan(0.05);
    }

    @Test
    void defaultGammaKeepsOrphanDropFractionBounded() {
        Fixture fixture = largeSyntheticFixture();
        ClusteringConfig config = ClusteringConfig.defaults().withGamma(ClusteringConfig.DEFAULT_GAMMA)
                .withDropUnclusteredOrphans(true);

        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(fixture.graph, config);
        int[] droppedArtifacts = {0};
        new ClusterPostProcessor().process(assignment, fixture.graph, config, fixture.kinds, null, GEN,
                (Diagnostic d) -> {
                    if ("clustering.orphans_dropped".equals(d.code())) {
                        Object count = d.details().get("droppedArtifactCount");
                        if (count instanceof Number number) {
                            droppedArtifacts[0] += number.intValue();
                        }
                    }
                });

        // SC-009: the dropped fraction must stay within an explicit bound — Leiden's small communities
        // must NOT silently uncluster a large share of the corpus. The straggler pairs (a small minority
        // of the 1.6k-node fixture) may drop, but the bound holds well under 10%.
        double droppedFraction = (double) droppedArtifacts[0] / fixture.graph.allArtifactIds.size();
        assertThat(droppedFraction).as("orphan-drop fraction must stay bounded (< 10%%)")
                .isLessThan(0.10);
    }

    /**
     * Proves the SC-004 band assertion above is NOT tautological on this fixture: a deliberately
     * miscalibrated, far-too-HIGH γ (1.0, above the 0.6 intra-community mesh weight) makes the CPM
     * penalty exceed the internal density, shattering the dense communities into sub-min fragments
     * that orphan-handling drops — so the median collapses BELOW the [10,50] band. The frozen default
     * γ keeps p50 mid-band; a degenerate γ does not. If the default γ were ever refrozen into a
     * shattering regime, the band test would flip. (Discriminator for Gate-2 I1; mirrors the real-corpus
     * sweep where γ≥0.01 drove OpenMRS p50 below 10.)
     */
    @Test
    void miscalibratedHighGammaCollapsesP50BelowBand_provingDiscrimination() {
        Fixture fixture = largeSyntheticFixture();
        ClusteringConfig defaultConfig = ClusteringConfig.defaults().withGamma(ClusteringConfig.DEFAULT_GAMMA);
        ClusteringConfig shatterConfig = ClusteringConfig.defaults().withGamma(1.0);

        int p50Default = p50Of(fixture, defaultConfig);
        int p50Shatter = p50Of(fixture, shatterConfig);

        assertThat(p50Default).as("sanity: default γ is in band").isBetween(10, 50);
        assertThat(p50Shatter)
                .as("a far-too-high γ shatters the communities so p50 collapses out of the [10,50] band")
                .isLessThan(10);
    }

    private static int p50Of(Fixture fixture, ClusteringConfig config) {
        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(fixture.graph, config);
        ClusterPostProcessor.Result result = new ClusterPostProcessor().process(
                assignment, fixture.graph, config, fixture.kinds, null, GEN, d -> { });
        List<Integer> sizes = new ArrayList<>();
        for (ClusterRecord cluster : result.clusters()) {
            sizes.add(cluster.memberArtifactIds().size());
        }
        Collections.sort(sizes);
        return percentile(sizes, 50);
    }

    private record Fixture(ClusteringGraph graph, Map<String, String> kinds) {}

    /**
     * ~60 dense communities (size 8..40, weight-0.6 mesh) chained by weak 0.12 bridges, plus 5 sub-min
     * straggler pairs weakly tied in — a representative OpenMRS-shaped corpus (~1.6k nodes). At
     * γ=DEFAULT_GAMMA the dense communities survive intact (p50≈29) while the straggler
     * pairs exercise the orphan-drop path.
     */
    private static Fixture largeSyntheticFixture() {
        Random random = new Random(7);
        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        Set<String> all = new LinkedHashSet<>();
        Map<String, String> kinds = new HashMap<>();

        int nCommunities = 60;
        List<String> firstNodes = new ArrayList<>();
        for (int c = 0; c < nCommunities; c++) {
            int size = 8 + random.nextInt(33); // 8..40
            String[] nodes = new String[size];
            for (int i = 0; i < size; i++) {
                nodes[i] = "c" + c + "_n" + i;
                all.add(nodes[i]);
                kinds.put(nodes[i], "java.class");
            }
            firstNodes.add(nodes[0]);
            mesh(adj, nodes, 0.6);
        }
        // weak bridges chaining consecutive communities (below the dense weight; Leiden keeps them apart)
        for (int c = 0; c < nCommunities - 1; c++) {
            edge(adj, firstNodes.get(c), firstNodes.get(c + 1), 0.12);
        }
        // 5 sub-minClusterSize straggler pairs, each weakly tied to a community first-node (below the
        // 0.50 orphan-merge floor → they exercise the drop path, bounded share).
        for (int s = 0; s < 5; s++) {
            String a = "stray" + s + "_a";
            String b = "stray" + s + "_b";
            all.add(a);
            all.add(b);
            kinds.put(a, "java.class");
            kinds.put(b, "java.class");
            edge(adj, a, b, 0.6);
            edge(adj, a, firstNodes.get(s), 0.12);
        }
        return new Fixture(new ClusteringGraph(adj, Set.of(), all), kinds);
    }

    static int percentile(List<Integer> sortedSizes, int p) {
        if (sortedSizes.isEmpty()) {
            return 0;
        }
        int rank = (int) Math.ceil((p / 100.0) * sortedSizes.size());
        int index = Math.min(Math.max(rank - 1, 0), sortedSizes.size() - 1);
        return sortedSizes.get(index);
    }

    private static void mesh(Map<String, Map<String, Double>> adj, String[] nodes, double weight) {
        for (int i = 0; i < nodes.length; i++) {
            for (int j = i + 1; j < nodes.length; j++) {
                edge(adj, nodes[i], nodes[j], weight);
            }
        }
    }

    private static void edge(Map<String, Map<String, Double>> adj, String a, String b, double w) {
        adj.computeIfAbsent(a, k -> new LinkedHashMap<>()).put(b, w);
        adj.computeIfAbsent(b, k -> new LinkedHashMap<>()).put(a, w);
    }
}
