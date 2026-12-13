package io.effective.retrieval.core.runtime.index;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 068/069 — the index-time clustering gate: OPT-IN (default OFF), enabled via
 * {@code pluginSettings.clustering.enabled = true}; absent/malformed → OFF.
 */
class IndexingCoordinatorClusteringGateTest {

    @Test
    void defaultsToDisabledWhenAbsentOrMalformed() {
        assertThat(IndexingCoordinator.clusteringEnabled(null)).isFalse();
        assertThat(IndexingCoordinator.clusteringEnabled(Map.of())).isFalse();
        assertThat(IndexingCoordinator.clusteringEnabled(Map.of("clustering", "not-a-map"))).isFalse();
        assertThat(IndexingCoordinator.clusteringEnabled(Map.of("clustering", Map.of()))).isFalse();
        // non-boolean enabled value falls back to the default (OFF)
        assertThat(IndexingCoordinator.clusteringEnabled(Map.of("clustering", Map.of("enabled", "yes")))).isFalse();
    }

    @Test
    void honoursExplicitBooleanFlag() {
        assertThat(IndexingCoordinator.clusteringEnabled(Map.of("clustering", Map.of("enabled", true)))).isTrue();
        assertThat(IndexingCoordinator.clusteringEnabled(Map.of("clustering", Map.of("enabled", false)))).isFalse();
    }

    @Test
    void nullEnabledValueDefaultsToDisabled() {
        Map<String, Object> clustering = new HashMap<>();
        clustering.put("enabled", null);
        assertThat(IndexingCoordinator.clusteringEnabled(Map.of("clustering", clustering))).isFalse();
    }
}
