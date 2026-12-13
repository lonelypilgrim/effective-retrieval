package io.effective.retrieval.cluster.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import java.util.function.Supplier;
import nl.cwts.networkanalysis.Clustering;
import nl.cwts.networkanalysis.LeidenAlgorithm;
import nl.cwts.networkanalysis.Network;
import nl.cwts.util.LargeDoubleArray;
import nl.cwts.util.LargeIntArray;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 455 (FR-001 step 2, plan D3), opt-in with {@code -Der.measure.graph.snapshots=<dir>} holding step 1's
 * {@code synthetic-2000.json} and {@code repo-6.json}. Per snapshot it measures the exact calling-thread bytes and
 * time of {@link LeidenClusterAlgorithm#run}, of its CWTS portion (Network + LeidenAlgorithm + findClustering on
 * the same edge arrays), and of {@link GraphProjection#project}. Construction = run − CWTS (an upper bound on the
 * audit-named boxed loop, since it also holds the assignment map). Production's edge arrays are not observable, so
 * the copy of lines (a)-(b) is fingerprinted against {@code run}'s output (assignments, raw cluster count,
 * isolated count) and against an independent formulation (edge count, total weight). Output: {@code leiden.json}.
 */
@EnabledIfSystemProperty(named = "er.measure.graph.snapshots", matches = ".+")
class LeidenAllocationMeasurement {

    private static final int WARMUP = 3;
    private static final int SAMPLES = 5;
    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    /** The edge arrays production feeds to {@code Network}: a copy of {@code run}'s steps (a)-(b). */
    record Edges(List<String> ids, int[] from, int[] to, double[] weights) {
    }

    @Test
    void measure() throws Exception {
        THREADS.setThreadAllocatedMemoryEnabled(true);
        Path dir = Path.of(System.getProperty("er.measure.graph.snapshots"));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("feature", "455-graph-cluster-allocation");
        report.put("step", "2-leiden");
        report.put("head", System.getProperty("er.measure.head", "unknown"));
        Map<String, Object> corpora = new LinkedHashMap<>();
        for (String corpus : List.of("synthetic-2000", "repo-6")) {
            corpora.put(corpus, corpus(new GraphSnapshotStore().load(dir.resolve(corpus + ".json"))));
        }
        report.put("corpora", corpora);
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(dir.resolve("leiden.json").toFile(),
                report);
        System.out.println("LEIDEN455-MEASURE " + corpora);
    }

    private static Map<String, Object> corpus(GraphSnapshot snapshot) {
        ClusteringConfig config = ClusteringConfig.defaults();
        ClusteringLinkScope scope = ClusteringLinkScope.frozen();
        assertThat(config.algorithm()).isEqualTo("leiden");
        ClusteringGraph graph = new GraphProjection().project(snapshot, scope, config);
        Edges edges = edges(graph);
        assertThat(edges.from()).as("the projected graph has edges, so run reaches CWTS").isNotEmpty();
        LeidenClusterAlgorithm.LeidenResult expected = new LeidenClusterAlgorithm().run(graph, config);
        Clustering clustering = cwts(edges, config);
        assertThat(assignments(edges, clustering)).as("CWTS portion reproduces run's assignments")
                .isEqualTo(expected.assignments());
        assertThat(clustering.getNClusters()).as("raw cluster count").isEqualTo(expected.rawClusterCount());
        assertThat(isolated(edges)).as("isolated node count").isEqualTo(expected.isolatedNodeCount());
        Independent independent = independent(graph);
        assertThat(edges.from().length).as("edge count, independent formulation").isEqualTo(independent.edges());
        assertThat(java.util.Arrays.stream(edges.weights()).sum()).as("total weight, independent formulation")
                .isCloseTo(independent.weight(), org.assertj.core.data.Offset.offset(1e-9));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("nodes", edges.ids().size());
        row.put("edges", edges.from().length);
        row.put("run", min(() -> new LeidenClusterAlgorithm().run(graph, config)));
        row.put("cwts", min(() -> cwts(edges, config)));
        row.put("projection", min(() -> new GraphProjection().project(snapshot, scope, config)));
        return row;
    }

    /** Lines (a)-(b) of {@code LeidenClusterAlgorithm.run}, outside the measured window. */
    static Edges edges(ClusteringGraph graph) {
        List<String> ids = new ArrayList<>(new TreeSet<>(graph.allArtifactIds));
        Map<String, Integer> idIndex = new HashMap<>(ids.size() * 2);
        for (int i = 0; i < ids.size(); i++) {
            idIndex.put(ids.get(i), i);
        }
        List<Integer> from = new ArrayList<>();
        List<Integer> to = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        for (String source : ids) {
            int u = idIndex.get(source);
            Map<String, Double> neighbors = graph.adjacency.getOrDefault(source, Map.of());
            for (String target : new TreeSet<>(neighbors.keySet())) {
                Integer v = idIndex.get(target);
                if (v != null && u < v) {
                    from.add(u);
                    to.add(v);
                    weights.add(neighbors.get(target));
                }
            }
        }
        return new Edges(ids, from.stream().mapToInt(Integer::intValue).toArray(),
                to.stream().mapToInt(Integer::intValue).toArray(),
                weights.stream().mapToDouble(Double::doubleValue).toArray());
    }

    record Independent(int edges, double weight) {
    }

    /** A second formulation of the edge set: every adjacency entry (s, t) with both ends projected and s < t. */
    static Independent independent(ClusteringGraph graph) {
        int edges = 0;
        double weight = 0;
        for (Map.Entry<String, Map<String, Double>> row : graph.adjacency.entrySet()) {
            if (!graph.allArtifactIds.contains(row.getKey())) {
                continue;
            }
            for (Map.Entry<String, Double> cell : row.getValue().entrySet()) {
                if (graph.allArtifactIds.contains(cell.getKey()) && row.getKey().compareTo(cell.getKey()) < 0) {
                    edges++;
                    weight += cell.getValue();
                }
            }
        }
        return new Independent(edges, weight);
    }

    static int isolated(Edges edges) {
        boolean[] incident = new boolean[edges.ids().size()];
        for (int i = 0; i < edges.from().length; i++) {
            incident[edges.from()[i]] = true;
            incident[edges.to()[i]] = true;
        }
        int n = 0;
        for (boolean b : incident) {
            n += b ? 0 : 1;
        }
        return n;
    }

    /** The CWTS calls {@code run} makes, with its arguments. */
    static Clustering cwts(Edges edges, ClusteringConfig config) {
        Network network = new Network(edges.ids().size(), true,
                new LargeIntArray[] {new LargeIntArray(edges.from()), new LargeIntArray(edges.to())},
                new LargeDoubleArray(edges.weights()), false, true);
        return new LeidenAlgorithm(config.gamma(), config.leidenMaxIterations(), 0.0,
                new Random(config.leidenSeed())).findClustering(network);
    }

    static Map<String, String> assignments(Edges edges, Clustering clustering) {
        Map<String, String> assignments = new LinkedHashMap<>();
        for (int i = 0; i < edges.ids().size(); i++) {
            assignments.put(edges.ids().get(i), "leiden-" + clustering.getCluster(i));
        }
        return assignments;
    }

    /** Minimum bytes and minimum nanos over {@link #SAMPLES} runs after {@link #WARMUP} warm-ups. */
    static Map<String, Object> min(Supplier<Object> action) {
        Object sink = null;
        for (int i = 0; i < WARMUP; i++) {
            sink = action.get();
        }
        long bytes = Long.MAX_VALUE;
        long nanos = Long.MAX_VALUE;
        for (int i = 0; i < SAMPLES; i++) {
            long b0 = THREADS.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            sink = action.get();
            nanos = Math.min(nanos, System.nanoTime() - t0);
            bytes = Math.min(bytes, THREADS.getCurrentThreadAllocatedBytes() - b0);
        }
        assertThat(sink).isNotNull();
        return Map.of("minBytes", bytes, "minNanos", nanos);
    }
}
