package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T002): {@link ModuleSource} enum has EXACTLY the documented constants — no extras,
 * no missing. Exact enum-constant-set assertion.
 */
class ModuleSourceTest {

    @Test
    void exactConstantSetNoExtrasMissing() {
        // arrange / act
        ModuleSource[] values = ModuleSource.values();

        // assert: exactly these 2 constants in declaration order
        assertThat(values).extracting(Enum::name).containsExactly(
                "DECLARED",
                "DEFAULTED"
        );
    }

    @Test
    void valueOfRoundTripsForEveryConstant() {
        for (ModuleSource ms : ModuleSource.values()) {
            assertThat(ModuleSource.valueOf(ms.name())).isSameAs(ms);
        }
    }
}
