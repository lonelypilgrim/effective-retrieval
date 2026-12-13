package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 080 — SC-002 / FR-004: the linearized lineage performs a number of
 * {@link ClusterIdGenerator#jaccard} calls proportional to the cluster count, NOT
 * its square. With an N-to-N 1:1 prior/current mapping (each current shares its
 * single entrypoint with exactly one prior) the inverted index yields exactly ONE
 * candidate per current → exactly N Jaccard calls, versus the legacy all-pairs
 * N×N. Asserted exactly, and linear growth confirmed across two sizes.
 */
class ClusterPostProcessorScalingTest {

    private static final ClusteringConfig CONFIG = ClusteringConfig.defaults();

    /** Counts jaccard invocations without altering behavior (delegates to super). */
    private static final class CountingIdGenerator extends ClusterIdGenerator {
        int jaccardCalls = 0;

        @Override
        public double jaccard(Set<String> prior, Set<String> current) {
            jaccardCalls++;
            return super.jaccard(prior, current);
        }
    }

    @Test
    void jaccardCallCountIsLinearInClusterCount() {
        int callsAt40 = jaccardCallsFor(40);
        int callsAt120 = jaccardCallsFor(120);

        // Exactly one candidate prior per current cluster ⇒ exactly N jaccard calls.
        assertThat(callsAt40).isEqualTo(40);
        assertThat(callsAt120).isEqualTo(120);

        // 3× the clusters ⇒ ~3× the work (linear), nowhere near the 9× a quadratic
        // would incur (legacy would be 1600 vs 14400 here).
        assertThat(callsAt120).isEqualTo(callsAt40 * 3);
        assertThat(callsAt120).isLessThan(callsAt40 * callsAt40); // << N² guard
    }

    /** Runs lineage over N disjoint clusters, each 1:1-matched to a prior, returns the jaccard call count. */
    private int jaccardCallsFor(int n) {
        CountingIdGenerator counter = new CountingIdGenerator();
        ClusterPostProcessor processor = new ClusterPostProcessor(counter);

        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        java.util.List<ClusterRecord> priors = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            String entrypoint = "s" + i;
            String component = "c" + i;
            // one struts.action entrypoint + java.class fillers to satisfy minClusterSize
            raw.put(entrypoint, component);
            kinds.put(entrypoint, "struts.action");
            raw.put("f" + i + "a", component);
            kinds.put("f" + i + "a", "java.class");
            raw.put("f" + i + "b", component);
            kinds.put("f" + i + "b", "java.class");
            priors.add(new ClusterRecord("P" + i, "P" + i, "P" + i,
                    List.of(entrypoint), List.of(), List.of(entrypoint),
                    Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    "h" + i, "gen-prior", List.of()));
        }

        ClusterSnapshot previous = new ClusterSnapshot("cluster-snapshot.v1", "gen-prior",
                priors.size(), 0, priors, Map.of());

        Map<String, Map<String, Double>> adj = new LinkedHashMap<>();
        for (String id : raw.keySet()) {
            adj.put(id, Map.of());
        }
        ClusteringGraph graph = new ClusteringGraph(adj, Set.of(), Set.copyOf(raw.keySet()));

        ClusterPostProcessor.Result result = processor.process(raw, graph, CONFIG, kinds, previous, "gen-cur");
        // Sanity: N current clusters, all STABLE (Jaccard 1.0 ≥ 0.65).
        assertThat(result.clusters()).hasSize(n);
        assertThat(result.lineageEntries()).hasSize(n);
        assertThat(result.lineageEntries()).allSatisfy(e -> assertThat(e.event()).isEqualTo("STABLE"));

        return counter.jaccardCalls;
    }
}
