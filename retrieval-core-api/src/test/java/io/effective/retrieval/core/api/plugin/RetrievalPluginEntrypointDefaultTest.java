package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T005a / FR-001, SC-006, C16) — backward-compat guard: a {@link RetrievalPlugin} that does
 * NOT override the new additive {@code entrypointKinds()} default method compiles and returns an empty
 * list (contributes no entrypoint kinds), exactly like every pre-existing plugin.
 */
class RetrievalPluginEntrypointDefaultTest {

    @Test
    void pluginNotOverridingEntrypointKindsReturnsEmptyDefault() {
        RetrievalPlugin legacy = () -> new PluginDescriptor("legacy", "0.1.0", List.of(), List.of(),
                List.of("legacy.kind"), List.of(), List.of(), List.of(), List.of(), List.of());
        assertThat(legacy.entrypointKinds()).isEmpty();
    }
}
