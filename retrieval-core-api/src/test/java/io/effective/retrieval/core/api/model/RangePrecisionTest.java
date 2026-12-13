package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T002): {@link RangePrecision} enum has EXACTLY the documented constants — no extras,
 * no missing. Exact enum-constant-set assertion.
 */
class RangePrecisionTest {

    @Test
    void exactConstantSetNoExtrasMissing() {
        // arrange / act
        RangePrecision[] values = RangePrecision.values();

        // assert: exactly these 5 constants in declaration order
        assertThat(values).extracting(Enum::name).containsExactly(
                "ARTIFACT_RANGE",
                "DECLARATION_LINE",
                "FILE_ONLY",
                "DERIVED_FROM_SOURCE_LOCATION",
                "UNKNOWN"
        );
    }

    @Test
    void valueOfRoundTripsForEveryConstant() {
        for (RangePrecision rp : RangePrecision.values()) {
            assertThat(RangePrecision.valueOf(rp.name())).isSameAs(rp);
        }
    }
}
