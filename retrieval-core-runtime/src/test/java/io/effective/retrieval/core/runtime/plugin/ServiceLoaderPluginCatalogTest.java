package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceLoaderPluginCatalogTest {
    @Test
    void validatesDeclarativeDependenciesAgainstEnabledPluginSet() {
        PluginDescriptor java = new PluginDescriptor("java-source", "0.1.0", List.of(), List.of(),
                List.of("java.class"), List.of("calls"), List.of("java.unresolved_symbol"),
                List.of(), List.of(), List.of());
        PluginDescriptor spring = new PluginDescriptor("spring-beans", "0.1.0",
                List.of(new PluginDependency("PLUGIN", "java-source", "[0.1,1.0)", false, null)),
                List.of(), List.of("spring.bean"), List.of("injects"), List.of("spring.injection_ambiguous"),
                List.of(), List.of(), List.of());

        ServiceLoaderPluginCatalog catalog = new ServiceLoaderPluginCatalog(new SchemaRegistry());

        assertThat(catalog.validate(List.of(java, spring))).isEmpty();
        assertThat(catalog.summaries(List.of(java, spring))).extracting("id")
                .containsExactly("java-source", "spring-beans");
    }
}
