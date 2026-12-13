package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T015, US3, FR-008) — per-index resolvers for the four new clustering settings
 * ({@code algorithm}/{@code gamma}/{@code leidenMaxIterations}/{@code leidenSeed}) in
 * {@code IndexingCoordinator}, mirroring the 081 {@code dropUnclusteredOrphans} resolver: absent →
 * default with NO diagnostic; present wrong TYPE → default + exactly one
 * {@code clustering.malformed_settings} WARN naming the key + observed type; valid value → applied.
 */
class ClusteringSettingsResolverTest {

    private List<Diagnostic> sink;

    private List<Diagnostic> warns() {
        return sink.stream().filter(d -> "clustering.malformed_settings".equals(d.code())).toList();
    }

    private static Map<String, Object> clustering(String key, Object value) {
        Map<String, Object> inner = new HashMap<>();
        inner.put(key, value);
        return Map.of("clustering", inner);
    }

    // ---- algorithm (String) ----

    @Test
    void algorithmAbsentDefaultsToNullNoWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringAlgorithm(null, "g", sink::add)).isNull();
        assertThat(IndexingCoordinator.clusteringAlgorithm(Map.of(), "g", sink::add)).isNull();
        assertThat(IndexingCoordinator.clusteringAlgorithm(Map.of("clustering", Map.of()), "g", sink::add)).isNull();
        assertThat(warns()).isEmpty();
    }

    @Test
    void algorithmValidStringApplied() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringAlgorithm(clustering("algorithm", "wcc"), "g", sink::add))
                .isEqualTo("wcc");
        // an unknown-but-string value is still passed through (the SELECTOR handles unknown names, not
        // the resolver — the resolver only rejects wrong TYPES).
        assertThat(IndexingCoordinator.clusteringAlgorithm(clustering("algorithm", "louvain"), "g", sink::add))
                .isEqualTo("louvain");
        assertThat(warns()).isEmpty();
    }

    @Test
    void algorithmWrongTypeDefaultsNullWithOneWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringAlgorithm(clustering("algorithm", 42), "g", sink::add)).isNull();
        assertThat(warns()).hasSize(1);
        assertThat(warns().get(0).details())
                .containsEntry("key", "pluginSettings.clustering.algorithm")
                .containsEntry("observedType", "Integer");
    }

    // ---- gamma (double) ----

    @Test
    void gammaAbsentDefaultsToNullNoWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringGamma(null, "g", sink::add)).isNull();
        assertThat(IndexingCoordinator.clusteringGamma(Map.of("clustering", Map.of()), "g", sink::add)).isNull();
        assertThat(warns()).isEmpty();
    }

    @Test
    void gammaValidNumberApplied() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringGamma(clustering("gamma", 0.01), "g", sink::add))
                .isEqualTo(0.01);
        // integers are accepted as a number and widened to double
        assertThat(IndexingCoordinator.clusteringGamma(clustering("gamma", 1), "g", sink::add))
                .isEqualTo(1.0);
        assertThat(warns()).isEmpty();
    }

    @Test
    void gammaWrongTypeDefaultsNullWithOneWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringGamma(clustering("gamma", "x"), "g", sink::add)).isNull();
        assertThat(warns()).hasSize(1);
        assertThat(warns().get(0).details())
                .containsEntry("key", "pluginSettings.clustering.gamma")
                .containsEntry("observedType", "String");
    }

    // ---- leidenMaxIterations (int) ----

    @Test
    void iterationsAbsentDefaultsNullNoWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringLeidenMaxIterations(Map.of(), "g", sink::add)).isNull();
        assertThat(warns()).isEmpty();
    }

    @Test
    void iterationsValidIntApplied() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringLeidenMaxIterations(clustering("leidenMaxIterations", 25), "g", sink::add))
                .isEqualTo(25);
        assertThat(warns()).isEmpty();
    }

    @Test
    void iterationsBooleanWrongTypeDefaultsNullWithOneWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringLeidenMaxIterations(clustering("leidenMaxIterations", true), "g", sink::add))
                .isNull();
        assertThat(warns()).hasSize(1);
        assertThat(warns().get(0).details())
                .containsEntry("key", "pluginSettings.clustering.leidenMaxIterations")
                .containsEntry("observedType", "Boolean");
    }

    // ---- leidenSeed (long) ----

    @Test
    void seedAbsentDefaultsNullNoWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringLeidenSeed(Map.of(), "g", sink::add)).isNull();
        assertThat(warns()).isEmpty();
    }

    @Test
    void seedValidNumberApplied() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringLeidenSeed(clustering("leidenSeed", 7), "g", sink::add))
                .isEqualTo(7L);
        assertThat(IndexingCoordinator.clusteringLeidenSeed(clustering("leidenSeed", 99L), "g", sink::add))
                .isEqualTo(99L);
        assertThat(warns()).isEmpty();
    }

    @Test
    void seedWrongTypeDefaultsNullWithOneWarn() {
        sink = new ArrayList<>();
        assertThat(IndexingCoordinator.clusteringLeidenSeed(clustering("leidenSeed", "x"), "g", sink::add)).isNull();
        assertThat(warns()).hasSize(1);
        assertThat(warns().get(0).details())
                .containsEntry("key", "pluginSettings.clustering.leidenSeed")
                .containsEntry("observedType", "String");
    }
}
