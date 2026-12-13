package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClusteringConfigTest {

    @Test
    void defaultsAreEnabled() {
        ClusteringConfig config = ClusteringConfig.defaults();

        assertTrue(config.enabled());
    }

    @Test
    void defaultValuesMatchSpec() {
        ClusteringConfig config = ClusteringConfig.defaults();

        assertEquals(0.98, config.hubDegreeThresholdPercentile(), 0.001);
        assertEquals(0.10, config.edgePruningThreshold(), 0.001);
        assertEquals(0.15, config.crossStackBonus(), 0.001);
        assertEquals(200, config.maxClusterSize());
        assertEquals(3, config.minClusterSize());
        assertEquals(0.30, config.connectivityThreshold(), 0.001);
        assertEquals(0.65, config.idStabilityJaccardMin(), 0.001);
    }

    @Test
    void defaultsAlwaysReturnsSameValues() {
        ClusteringConfig a = ClusteringConfig.defaults();
        ClusteringConfig b = ClusteringConfig.defaults();

        assertEquals(a.enabled(), b.enabled());
        assertEquals(a.maxClusterSize(), b.maxClusterSize());
        assertEquals(a.minClusterSize(), b.minClusterSize());
        assertEquals(a.idStabilityJaccardMin(), b.idStabilityJaccardMin(), 0.001);
    }

    @Test
    void customConfigPreservesAllFields() {
        ClusteringConfig config = new ClusteringConfig(
                false, 0.95, 0.05, 0.20, 150, 5, 0.40, 0.75
        );

        assertFalse(config.enabled());
        assertEquals(0.95, config.hubDegreeThresholdPercentile(), 0.001);
        assertEquals(0.05, config.edgePruningThreshold(), 0.001);
        assertEquals(0.20, config.crossStackBonus(), 0.001);
        assertEquals(150, config.maxClusterSize());
        assertEquals(5, config.minClusterSize());
        assertEquals(0.40, config.connectivityThreshold(), 0.001);
        assertEquals(0.75, config.idStabilityJaccardMin(), 0.001);
    }
}
