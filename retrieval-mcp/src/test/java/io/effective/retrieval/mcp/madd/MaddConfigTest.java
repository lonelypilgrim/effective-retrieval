package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MaddConfigTest {

    @Test
    void defaultsMatchSpec() {
        MaddConfig config = MaddConfig.defaults();
        assertThat(config.globalThresholdCapBytes()).isEqualTo(32_768);
        assertThat(config.maxEntries()).isEqualTo(64);
        assertThat(config.maxCompressedBytes()).isEqualTo(32L * 1024 * 1024);
        assertThat(config.baseTtlMillis()).isEqualTo(300_000L);
        assertThat(config.absoluteCapMillis()).isEqualTo(900_000L);
        assertThat(config.autoDefaultEnabled()).isTrue();
    }

    @Test
    void directThresholdIsHalfMaxResponseSizeCappedAt32K() {
        MaddConfig config = MaddConfig.defaults();
        // 65536/2 = 32768, capped at 32768.
        assertThat(config.directThresholdBytes(65_536)).isEqualTo(32_768);
        // 16000/2 = 8000, below the cap.
        assertThat(config.directThresholdBytes(16_000)).isEqualTo(8_000);
        // 262144/2 = 131072, capped at 32768.
        assertThat(config.directThresholdBytes(262_144)).isEqualTo(32_768);
    }

    @Test
    void overridesFromServerOptions() {
        MaddConfig config = new MaddConfig(10_000, 8, 1_000_000, 60_000, 120_000, true);
        assertThat(config.directThresholdBytes(40_000)).isEqualTo(10_000);
        assertThat(config.maxEntries()).isEqualTo(8);
        assertThat(config.autoDefaultEnabled()).isTrue();
    }

    @Test
    void rejectsInvalidConfig() {
        assertThatThrownBy(() -> new MaddConfig(0, 64, 1, 1, 1, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaddConfig(1, 64, 1, 1000, 500, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("absoluteCapMillis");
        assertThatThrownBy(() -> MaddConfig.defaults().directThresholdBytes(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
