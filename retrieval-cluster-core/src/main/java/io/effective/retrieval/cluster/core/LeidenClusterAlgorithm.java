package io.effective.retrieval.cluster.core;

import nl.cwts.networkanalysis.Clustering;
import nl.cwts.networkanalysis.LeidenAlgorithm;
import nl.cwts.networkanalysis.Network;
import nl.cwts.util.LargeDoubleArray;
import nl.cwts.util.LargeIntArray;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;

/**
 * Feature 159 — Leiden community-detection adapter over the CWTS {@code nl.cwts:networkanalysis}
 * reference implementation (CPM objective, resolution-limit-free, γ = the granularity knob).
 *
 * <p>Implements the shared {@link ClusterAlgorithmProvider} contract; {@link #assignComponents} simply
 * returns {@link #run(ClusteringGraph, ClusteringConfig)}.assignments(). The richer {@link LeidenResult}
 * carries the run statistics (iterations, raw cluster count, isolated-node count) so the indexing-step
 * selector — which holds the snapshot generationId that {@code Diagnostic} requires — can emit the
 * {@code clustering.leiden_run} INFO diagnostic; the bare provider never touches the Diagnostic model.
 *
 * <p><b>Determinism</b> (FR-006/FR-006a) is anchored by (a) sorting artifact ids into the int vertex
 * index, (b) building the CWTS edge arrays by iterating nodes in sorted order and neighbors in sorted
 * order with one entry per undirected edge {@code u<v}, (c) a fixed-seed {@link Random} ({@code
 * randomness=0.0} alone is NOT sufficient — the Random is still consumed for visit/tie-break order),
 * and (d) returning a sorted-id-iteration-order {@link LinkedHashMap} (downstream
 * {@code ClusterPostProcessor.groupByComponent} re-buckets by first-encounter order).
 */
class LeidenClusterAlgorithm implements ClusterAlgorithmProvider {

    /** Adapter run result: the assignment map plus the stats the selector reports as diagnostics. */
    record LeidenResult(Map<String, String> assignments, int iterations,
                        int rawClusterCount, int isolatedNodeCount) {}

    @Override
    public Map<String, String> assignComponents(ClusteringGraph graph, ClusteringConfig config) {
        return run(graph, config).assignments();
    }

    LeidenResult run(ClusteringGraph graph, ClusteringConfig config) {
        // (a) sorted vertex order = cross-run determinism anchor.
        List<String> ids = new ArrayList<>(new TreeSet<>(graph.allArtifactIds));
        int nNodes = ids.size();

        // GUARD: CWTS Network ctor throws NegativeArraySizeException on 0 nodes; mirror WCC's empty map.
        if (nNodes == 0) {
            return new LeidenResult(new LinkedHashMap<>(), 0, 0, 0);
        }

        Map<String, Integer> idIndex = new HashMap<>(nNodes * 2);
        for (int i = 0; i < nNodes; i++) {
            idIndex.put(ids.get(i), i);
        }

        // (b) one entry per undirected edge u<v, iterating nodes then neighbors in sorted order so the
        // from/to/weight arrays are byte-identical run-to-run regardless of the input map's hash order.
        List<Integer> from = new ArrayList<>();
        List<Integer> to = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        boolean[] hasEdge = new boolean[nNodes];
        for (String source : ids) {
            int u = idIndex.get(source);
            Map<String, Double> neighbors = graph.adjacency.getOrDefault(source, Map.of());
            // sort neighbor ids for stable emission order
            for (String target : new TreeSet<>(neighbors.keySet())) {
                Integer vBox = idIndex.get(target);
                if (vBox == null) {
                    continue; // neighbor not an owned/clustered node — skip (mirrors projection set)
                }
                int v = vBox;
                if (u < v) {
                    from.add(u);
                    to.add(v);
                    weights.add(neighbors.get(target));
                    hasEdge[u] = true;
                    hasEdge[v] = true;
                }
            }
        }

        int isolatedNodeCount = 0;
        for (boolean incident : hasEdge) {
            if (!incident) {
                isolatedNodeCount++;
            }
        }

        Clustering clustering;
        int iterations = config.leidenMaxIterations();
        if (from.isEmpty()) {
            // nNodes>0 with zero edges: every node is its own singleton (no Network — avoids edge
            // arrays / keeps the result trivially deterministic).
            Map<String, String> singletons = new LinkedHashMap<>();
            for (int i = 0; i < nNodes; i++) {
                singletons.put(ids.get(i), "leiden-" + i);
            }
            return new LeidenResult(singletons, 0, nNodes, isolatedNodeCount);
        }

        Network network = new Network(
                nNodes,
                true,
                new LargeIntArray[] {new LargeIntArray(toIntArray(from)), new LargeIntArray(toIntArray(to))},
                new LargeDoubleArray(toDoubleArray(weights)),
                false,
                true);

        LeidenAlgorithm leiden = new LeidenAlgorithm(
                config.gamma(), config.leidenMaxIterations(), 0.0, new Random(config.leidenSeed()));
        clustering = leiden.findClustering(network);

        // (d) sorted-id-iteration-order LinkedHashMap, keyed "leiden-" + clusterIndex.
        Map<String, String> assignments = new LinkedHashMap<>();
        for (int i = 0; i < nNodes; i++) {
            assignments.put(ids.get(i), "leiden-" + clustering.getCluster(i));
        }

        return new LeidenResult(assignments, iterations, clustering.getNClusters(), isolatedNodeCount);
    }

    private static int[] toIntArray(List<Integer> values) {
        int[] array = new int[values.size()];
        for (int i = 0; i < array.length; i++) {
            array[i] = values.get(i);
        }
        return array;
    }

    private static double[] toDoubleArray(List<Double> values) {
        double[] array = new double[values.size()];
        for (int i = 0; i < array.length; i++) {
            array[i] = values.get(i);
        }
        return array;
    }
}
