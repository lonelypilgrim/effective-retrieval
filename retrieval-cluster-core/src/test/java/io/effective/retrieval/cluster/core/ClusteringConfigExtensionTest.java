package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T003, FR-008) — additive extension of {@link ClusteringConfig} with the four new
 * Leiden settings (algorithm/gamma/leidenMaxIterations/leidenSeed), keeping the existing 8-arg and
 * (former-canonical) 9-arg constructors compiling and filling the new fields with defaults.
 */
class ClusteringConfigExtensionTest {

    @Test
    void eightArgConstructorFillsNewFieldsWithDefaults() {
        ClusteringConfig config = new ClusteringConfig(
                true, 0.98, 0.10, 0.15, 200, 3, 0.30, 0.65);

        assertThat(config.dropUnclusteredOrphans()).isTrue();
        assertThat(config.algorithm()).isEqualTo("leiden");
        assertThat(config.gamma()).isEqualTo(ClusteringConfig.DEFAULT_GAMMA);
        assertThat(config.leidenMaxIterations()).isEqualTo(10);
        assertThat(config.leidenSeed()).isEqualTo(42L);
    }

    @Test
    void nineArgConstructorFillsNewFieldsWithDefaults() {
        ClusteringConfig config = new ClusteringConfig(
                true, 0.98, 0.10, 0.15, 200, 3, 0.30, 0.65, false);

        assertThat(config.dropUnclusteredOrphans()).isFalse();
        assertThat(config.algorithm()).isEqualTo("leiden");
        assertThat(config.gamma()).isEqualTo(ClusteringConfig.DEFAULT_GAMMA);
        assertThat(config.leidenMaxIterations()).isEqualTo(10);
        assertThat(config.leidenSeed()).isEqualTo(42L);
    }

    @Test
    void thirteenArgCanonicalConstructorSetsEveryField() {
        ClusteringConfig config = new ClusteringConfig(
                false, 0.97, 0.05, 0.20, 150, 5, 0.40, 0.75, false,
                "wcc", 0.003, 7, 99L);

        assertThat(config.enabled()).isFalse();
        assertThat(config.dropUnclusteredOrphans()).isFalse();
        assertThat(config.algorithm()).isEqualTo("wcc");
        assertThat(config.gamma()).isEqualTo(0.003);
        assertThat(config.leidenMaxIterations()).isEqualTo(7);
        assertThat(config.leidenSeed()).isEqualTo(99L);
    }

    @Test
    void defaultsAlgorithmIsLeiden() {
        assertThat(ClusteringConfig.defaults().algorithm()).isEqualTo("leiden");
    }

    @Test
    void defaultsGammaIsTheNamedCalibrationPendingConstantAndPositive() {
        // Asserted via the named symbol (NOT a numeric literal) so freezing the constant in T020
        // does not break this test; only the named-default wiring is under test here.
        assertThat(ClusteringConfig.defaults().gamma())
                .isEqualTo(ClusteringConfig.DEFAULT_GAMMA);
        assertThat(ClusteringConfig.DEFAULT_GAMMA).isGreaterThan(0.0);
    }

    @Test
    void defaultsLeidenIterationsAndSeed() {
        assertThat(ClusteringConfig.defaults().leidenMaxIterations()).isEqualTo(10);
        assertThat(ClusteringConfig.defaults().leidenSeed()).isEqualTo(42L);
    }

    @Test
    void withAlgorithmChangesOnlyAlgorithm() {
        ClusteringConfig base = ClusteringConfig.defaults();
        ClusteringConfig changed = base.withAlgorithm("wcc");

        assertThat(changed.algorithm()).isEqualTo("wcc");
        // every other field unchanged
        assertThat(changed.gamma()).isEqualTo(base.gamma());
        assertThat(changed.leidenMaxIterations()).isEqualTo(base.leidenMaxIterations());
        assertThat(changed.leidenSeed()).isEqualTo(base.leidenSeed());
        assertThat(changed.enabled()).isEqualTo(base.enabled());
        assertThat(changed.dropUnclusteredOrphans()).isEqualTo(base.dropUnclusteredOrphans());
        assertThat(changed.maxClusterSize()).isEqualTo(base.maxClusterSize());
        assertThat(changed.minClusterSize()).isEqualTo(base.minClusterSize());
        assertThat(changed.connectivityThreshold()).isEqualTo(base.connectivityThreshold());
    }

    @Test
    void withGammaChangesOnlyGamma() {
        ClusteringConfig base = ClusteringConfig.defaults();
        ClusteringConfig changed = base.withGamma(0.012);

        assertThat(changed.gamma()).isEqualTo(0.012);
        assertThat(changed.algorithm()).isEqualTo(base.algorithm());
        assertThat(changed.leidenMaxIterations()).isEqualTo(base.leidenMaxIterations());
        assertThat(changed.leidenSeed()).isEqualTo(base.leidenSeed());
    }

    @Test
    void withLeidenMaxIterationsChangesOnlyIterations() {
        ClusteringConfig base = ClusteringConfig.defaults();
        ClusteringConfig changed = base.withLeidenMaxIterations(25);

        assertThat(changed.leidenMaxIterations()).isEqualTo(25);
        assertThat(changed.algorithm()).isEqualTo(base.algorithm());
        assertThat(changed.gamma()).isEqualTo(base.gamma());
        assertThat(changed.leidenSeed()).isEqualTo(base.leidenSeed());
    }

    @Test
    void withLeidenSeedChangesOnlySeed() {
        ClusteringConfig base = ClusteringConfig.defaults();
        ClusteringConfig changed = base.withLeidenSeed(7L);

        assertThat(changed.leidenSeed()).isEqualTo(7L);
        assertThat(changed.algorithm()).isEqualTo(base.algorithm());
        assertThat(changed.gamma()).isEqualTo(base.gamma());
        assertThat(changed.leidenMaxIterations()).isEqualTo(base.leidenMaxIterations());
    }

    @Test
    void withDropUnclusteredOrphansStillPreservesNewFields() {
        ClusteringConfig base = ClusteringConfig.defaults().withAlgorithm("wcc").withGamma(0.5)
                .withLeidenMaxIterations(3).withLeidenSeed(11L);
        ClusteringConfig changed = base.withDropUnclusteredOrphans(false);

        assertThat(changed.dropUnclusteredOrphans()).isFalse();
        assertThat(changed.algorithm()).isEqualTo("wcc");
        assertThat(changed.gamma()).isEqualTo(0.5);
        assertThat(changed.leidenMaxIterations()).isEqualTo(3);
        assertThat(changed.leidenSeed()).isEqualTo(11L);
    }
}
