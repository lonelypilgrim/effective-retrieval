package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginDescriptorValidatorTest {
    @Test
    void rejectsMalformedNamespacedStringsAndMissingRequirements() {
        ServiceLoaderPluginCatalog catalog = new ServiceLoaderPluginCatalog(new SchemaRegistry());
        PluginDescriptor descriptor = new PluginDescriptor("bad plugin", "0.1.0", List.of(), List.of(),
                List.of("bad kind"), List.of("reads"), List.of("diag.bad"), List.of(), List.of(), List.of());

        assertThat(catalog.validate(List.of(descriptor))).extracting("code")
                .contains("plugin.invalid_descriptor");
    }

    @Test
    void reportsOptionalDependencyAsDegradedRatherThanFatal() {
        ServiceLoaderPluginCatalog catalog = new ServiceLoaderPluginCatalog(new SchemaRegistry());
        PluginDescriptor descriptor = new PluginDescriptor("spring-beans", "0.1.0", List.of(),
                List.of(new PluginDependency("CAPABILITY", "config.property-model", "[0.1,1.0)", true,
                        "Skip property-to-bean links")),
                List.of("spring.bean"), List.of("injects"), List.of("spring.injection_ambiguous"),
                List.of(), List.of(), List.of());

        assertThat(catalog.validate(List.of(descriptor))).extracting("code")
                .contains("plugin.optional_missing")
                .doesNotContain("plugin.required_missing");
    }
}
