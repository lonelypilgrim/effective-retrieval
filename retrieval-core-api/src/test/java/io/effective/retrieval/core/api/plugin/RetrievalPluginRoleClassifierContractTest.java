package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import org.junit.jupiter.api.Test;

class RetrievalPluginRoleClassifierContractTest {
    @Test
    void defaultRoleClassifiersKeepsExistingPluginsCompatible() {
        RetrievalPlugin plugin = () -> new PluginDescriptor("minimal", "0.1.0", List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());

        assertThat(plugin.roleClassifiers()).isEmpty();
    }
}
