package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginLifecycleState;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginLifecycleValidatorTest {
    @Test
    void compatiblePluginReachesDocumentationRegisteredState() {
        PluginDescriptor descriptor = new PluginDescriptor("spring-beans", "0.1.0", List.of(), List.of(),
                List.of("spring.bean"), List.of("spring.injects"), List.of(), List.of(), List.of(), List.of());

        assertThat(new PluginLifecycleService().evaluate(List.of(descriptor)).getFirst().state())
                .isEqualTo(PluginLifecycleState.DOCUMENTATION_REGISTERED);
    }
}
