package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 159 (T019, US4/FR-013) — runnable γ-calibration harness. This is a MAIN-CLASS, deliberately
 * NOT a JUnit test, so it is NEVER executed by {@code ./mvnw verify}; the orchestrator runs it manually
 * against a fresh OpenMRS index and freezes the chosen γ in T020.
 *
 * <p>Usage:
 * <pre>
 *   java -cp &lt;cluster-core test classpath&gt; \
 *        io.effective.retrieval.cluster.core.GammaCalibrationHarness \
 *        &lt;path-to-graph-snapshot.json.gz&gt;
 * </pre>
 *
 * <p>It loads a persisted {@link GraphSnapshot}, projects it once, then for each γ in the sweep
 * {@code {0.0001 … 0.05}} runs Leiden + the real {@link ClusterPostProcessor} and prints AGGREGATE-ONLY
 * metrics per γ (cluster count, p10/p50/p90 member size, largest cluster, singleton count,
 * orphan-dropped count + fraction, splitOversized fire rate). NO project source is read or echoed —
 * counts/bounds/distributions only (Principle V). The chosen default γ is project-overridable, NOT
 * OpenMRS-locked.
 */
public final class GammaCalibrationHarness {

    /** The calibration sweep — extends below 0.001 because CPM γ is NOT in modularity units. */
    static final double[] GAMMA_SWEEP = {
            0.0001, 0.0002, 0.0005, 0.001, 0.002, 0.005, 0.01, 0.02, 0.05};

    private GammaCalibrationHarness() {
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Usage: GammaCalibrationHarness <path-to-graph-snapshot.json[.gz]>");
            System.exit(2);
            return;
        }
        GraphSnapshot snapshot = new GraphSnapshotStore().load(Path.of(args[0]));
        ClusteringLinkScope registry = ClusteringLinkScope.frozen();

        Map<String, String> artifactKindIndex = new HashMap<>();
        for (Artifact artifact : snapshot.artifacts()) {
            artifactKindIndex.put(artifact.id(), artifact.kind());
        }

        System.out.println("# Feature 159 γ-calibration sweep (aggregate-only)");
        System.out.printf("# %-8s %8s %6s %6s %6s %8s %10s %14s %12s%n",
                "gamma", "clusters", "p10", "p50", "p90", "largest", "singleton", "orphanDropped", "splitFire%");

        for (double gamma : GAMMA_SWEEP) {
            ClusteringConfig config = ClusteringConfig.defaults().withAlgorithm("leiden").withGamma(gamma);
            ClusteringGraph graph = new GraphProjection().project(snapshot, registry, config);
            Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, config);

            int[] orphanDropped = {0};
            ClusterPostProcessor.Result result = new ClusterPostProcessor().process(
                    assignment, graph, config, artifactKindIndex, null, "calibration",
                    diagnostic -> {
                        if ("clustering.orphans_dropped".equals(diagnostic.code())) {
                            Object count = diagnostic.details().get("droppedArtifactCount");
                            if (count instanceof Number number) {
                                orphanDropped[0] += number.intValue();
                            }
                        }
                    });

            printRow(gamma, result.clusters(), graph.allArtifactIds.size(), orphanDropped[0], config);
        }
    }

    private static void printRow(double gamma, List<ClusterRecord> clusters, int totalArtifacts,
                                 int orphanDropped, ClusteringConfig config) {
        List<Integer> sizes = new ArrayList<>();
        int singletons = 0;
        int largest = 0;
        int splitFired = 0;
        for (ClusterRecord cluster : clusters) {
            int size = cluster.memberArtifactIds().size();
            sizes.add(size);
            if (size == 1) {
                singletons++;
            }
            largest = Math.max(largest, size);
            // splitOversized fires when a community exceeded maxClusterSize before splitting; we proxy
            // its fire-rate by counting clusters at exactly the cap (the conservative observable signal).
            if (size >= config.maxClusterSize()) {
                splitFired++;
            }
        }
        Collections.sort(sizes);
        double splitFirePct = clusters.isEmpty() ? 0.0 : (100.0 * splitFired) / clusters.size();
        double dropFrac = totalArtifacts == 0 ? 0.0 : (100.0 * orphanDropped) / totalArtifacts;
        System.out.printf("  %-8.4f %8d %6d %6d %6d %8d %10d %14d %12.2f  nodes=%d dropFrac=%.1f%%%n",
                gamma, clusters.size(),
                percentile(sizes, 10), percentile(sizes, 50), percentile(sizes, 90),
                largest, singletons, orphanDropped, splitFirePct, totalArtifacts, dropFrac);
    }

    /** Nearest-rank percentile of a pre-sorted size list (0 when empty). */
    static int percentile(List<Integer> sortedSizes, int p) {
        if (sortedSizes.isEmpty()) {
            return 0;
        }
        int rank = (int) Math.ceil((p / 100.0) * sortedSizes.size());
        int index = Math.min(Math.max(rank - 1, 0), sortedSizes.size() - 1);
        return sortedSizes.get(index);
    }
}
