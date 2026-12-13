package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RequiredPluginDiagnosticsTest {
    @Test
    void reportsMissingRequiredPluginWithStableDiagnosticCode() {
        PluginDescriptor descriptor = new PluginDescriptor("hibernate", "0.1.0",
                List.of(new PluginDependency("PLUGIN", "jpa-core", "[0.1,1.0)", false, "fail")), List.of(),
                List.of("hibernate.entity"), List.of("hibernate.maps"), List.of(), List.of(), List.of(), List.of());

        assertThat(new PluginLifecycleService().evaluate(List.of(descriptor)).getFirst().diagnostics())
                .containsExactly("plugin.required_missing:jpa-core");
    }
}
