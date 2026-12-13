package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 081 — {@code pluginSettings.clustering.dropUnclusteredOrphans} parsing: default TRUE
 * (drop), explicit false honored, malformed → default + one {@code clustering.malformed_settings}
 * WARN (mirrors the {@code clustering.enabled} gate semantics).
 */
class IndexingCoordinatorDropOrphansSettingTest {

    private List<Diagnostic> sink;

    private boolean resolve(Map<String, Object> pluginSettings) {
        sink = new ArrayList<>();
        return IndexingCoordinator.dropUnclusteredOrphans(pluginSettings, "gen-test", sink::add);
    }

    private List<Diagnostic> warns() {
        return sink.stream().filter(d -> "clustering.malformed_settings".equals(d.code())).toList();
    }

    @Test
    void defaultsToTrueWhenAbsentOrNotAClusteringMap() {
        assertThat(resolve(null)).isTrue();
        assertThat(warns()).isEmpty();
        assertThat(resolve(Map.of())).isTrue();
        assertThat(warns()).isEmpty();
        assertThat(resolve(Map.of("clustering", "not-a-map"))).isTrue();
        assertThat(warns()).isEmpty();
        assertThat(resolve(Map.of("clustering", Map.of()))).isTrue();
        assertThat(warns()).isEmpty();
    }

    @Test
    void honoursExplicitBoolean() {
        assertThat(resolve(Map.of("clustering", Map.of("dropUnclusteredOrphans", true)))).isTrue();
        assertThat(warns()).isEmpty();
        assertThat(resolve(Map.of("clustering", Map.of("dropUnclusteredOrphans", false)))).isFalse();
        assertThat(warns()).isEmpty();
    }

    @Test
    void nullValueDefaultsToTrueNoWarn() {
        Map<String, Object> clustering = new HashMap<>();
        clustering.put("dropUnclusteredOrphans", null);
        assertThat(resolve(Map.of("clustering", clustering))).isTrue();
        assertThat(warns()).isEmpty();
    }

    @Test
    void malformedValueDefaultsToTrueWithOneWarn() {
        assertThat(resolve(Map.of("clustering", Map.of("dropUnclusteredOrphans", "yes")))).isTrue();
        assertThat(warns()).hasSize(1);
        assertThat(warns().get(0).details())
                .containsEntry("key", "pluginSettings.clustering.dropUnclusteredOrphans")
                .containsEntry("observedType", "String");
    }
}
