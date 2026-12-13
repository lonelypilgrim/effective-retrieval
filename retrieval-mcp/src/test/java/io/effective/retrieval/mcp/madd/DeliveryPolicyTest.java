package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** DeliveryPolicy parse + the FR-039 gate-aware resolve. */
class DeliveryPolicyTest {

    @Test
    void parseIsCaseInsensitiveAndRejectsUnknown() {
        assertThat(DeliveryPolicy.parse("AUTO")).isEqualTo(DeliveryPolicy.AUTO);
        assertThat(DeliveryPolicy.parse(" defer ")).isEqualTo(DeliveryPolicy.DEFER);
        assertThat(DeliveryPolicy.parse("direct")).isEqualTo(DeliveryPolicy.DIRECT);
        assertThat(DeliveryPolicy.parse(null)).isNull();
        assertThat(DeliveryPolicy.parse("")).isNull();
        assertThatThrownBy(() -> DeliveryPolicy.parse("eager"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("deliveryPolicy");
    }

    @Test
    void resolveHonoursGateForAbsentPolicy() {
        // Gate OFF: absent → DIRECT (conservative, FR-039).
        assertThat(DeliveryPolicy.resolve(null, false)).isEqualTo(DeliveryPolicy.DIRECT);
        // Gate ON: absent → AUTO.
        assertThat(DeliveryPolicy.resolve(null, true)).isEqualTo(DeliveryPolicy.AUTO);
        // Explicit always honoured regardless of gate.
        assertThat(DeliveryPolicy.resolve("auto", false)).isEqualTo(DeliveryPolicy.AUTO);
        assertThat(DeliveryPolicy.resolve("defer", false)).isEqualTo(DeliveryPolicy.DEFER);
    }
}
