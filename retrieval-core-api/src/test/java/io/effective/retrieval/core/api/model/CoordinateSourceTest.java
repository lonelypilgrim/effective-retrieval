package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T002): {@link CoordinateSource} enum has EXACTLY the documented constants — no extras,
 * no missing. Exact enum-constant-set assertion.
 */
class CoordinateSourceTest {

    @Test
    void exactConstantSetNoExtrasMissing() {
        // arrange / act
        CoordinateSource[] values = CoordinateSource.values();

        // assert: exactly these 3 constants in declaration order
        assertThat(values).extracting(Enum::name).containsExactly(
                "PRIMARY_EVIDENCE",
                "SOURCE_LOCATION_STRING",
                "NONE"
        );
    }

    @Test
    void valueOfRoundTripsForEveryConstant() {
        for (CoordinateSource cs : CoordinateSource.values()) {
            assertThat(CoordinateSource.valueOf(cs.name())).isSameAs(cs);
        }
    }
}
