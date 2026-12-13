package io.effective.retrieval.core.runtime.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 178 (T011/US1 Acceptance Scenario #3): the registry feature does NOT weaken the existing
 * {@code plugin.invalid_descriptor} path. A descriptor whose {@code linkTypes()} carries a
 * syntactically invalid namespaced string still yields {@code plugin.invalid_descriptor} from
 * {@link ServiceLoaderPluginCatalog#validate}.
 */
class DescriptorShapeValidationTest {

    @Test
    void invalidLinkTypeStillYieldsInvalidDescriptorDiagnostic() {
        PluginDescriptor bad = new PluginDescriptor("demo", "1", List.of(), List.of(), List.of(),
                List.of("NotANamespacedType"), List.of(), List.of(), List.of(), List.of());

        List<Diagnostic> diagnostics = new ServiceLoaderPluginCatalog(new SchemaRegistry())
                .validate(List.of(bad));

        assertThat(diagnostics).extracting(Diagnostic::code).contains("plugin.invalid_descriptor");
    }

    @Test
    void validLinkTypeYieldsNoInvalidDescriptorDiagnostic() {
        PluginDescriptor good = new PluginDescriptor("demo", "1", List.of(), List.of(), List.of(),
                List.of("demo.touches"), List.of(), List.of(), List.of(), List.of());

        List<Diagnostic> diagnostics = new ServiceLoaderPluginCatalog(new SchemaRegistry())
                .validate(List.of(good));

        assertThat(diagnostics).extracting(Diagnostic::code).doesNotContain("plugin.invalid_descriptor");
    }
}
