package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T014, US3, FR-005/SC-005) — CPM resolution monotonicity: on the same graph a higher γ
 * yields at least as many distinct clusters as a lower γ.
 */
class LeidenGammaMonotonicityTest {

    @Test
    void higherGammaProducesAtLeastAsManyClusters() {
        ClusteringGraph graph = LeidenConnectivityInvariantTest.thirtySixNodeFixture();

        int lowGamma = distinctClusters(graph, 0.0005);
        int midGamma = distinctClusters(graph, 0.01);
        int highGamma = distinctClusters(graph, 0.1);

        assertThat(midGamma).isGreaterThanOrEqualTo(lowGamma);
        assertThat(highGamma).isGreaterThanOrEqualTo(midGamma);
        // sanity: the extremes are actually different (coarse vs fully shattered) so this is not vacuous
        assertThat(highGamma).isGreaterThan(lowGamma);
    }

    @Test
    void veryHighGammaShattersIntoSingletons() {
        ClusteringGraph graph = LeidenConnectivityInvariantTest.thirtySixNodeFixture();
        // 36-node fixture → at γ=0.1 every node is its own community (probed empirically)
        assertThat(distinctClusters(graph, 0.1)).isEqualTo(36);
    }

    private static int distinctClusters(ClusteringGraph graph, double gamma) {
        ClusteringConfig config = ClusteringConfig.defaults().withAlgorithm("leiden").withGamma(gamma);
        Map<String, String> assignment = new LeidenClusterAlgorithm().assignComponents(graph, config);
        return Set.copyOf(assignment.values()).size();
    }
}
