package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.schema.EdgeTypeDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.List;
import java.util.Set;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 178 (T019/US3, FR-012): {@code has_risk} is co-declared by 4 REAL plugins (java-source,
 * properties, spring-security, struts-xml) via the identical {@code MigrationRiskFields.HAS_RISK}
 * constant. The registry resolves it to a SINGLE entry with the sorted 4-plugin owning list and
 * validates cleanly — co-declaration with identical metadata is legal, never a conflict.
 */
class EdgeTypeHasRiskMultiOwnerTest {

    private static final Set<String> HAS_RISK_DECLARERS =
            Set.of("java-source", "properties", "spring-security", "struts-xml");

    @Test
    void hasRiskResolvesToOneEntryWithFourSortedOwnersAndNoConflict() {
        List<PluginDescriptor> declarers = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .filter(d -> HAS_RISK_DECLARERS.contains(d.id()))
                .toList();

        assertThat(declarers).as("all four has_risk declarers are on the classpath").hasSize(4);

        assertThatCode(() -> {
            EdgeTypeRegistry registry = EdgeTypeRegistry.build(declarers, new SchemaRegistry());
            EdgeTypeDescriptor hasRisk = registry.lookup("has_risk")
                    .orElseThrow(() -> new AssertionError("has_risk missing"));
            assertThat(hasRisk.owningPlugins())
                    .containsExactly("java-source", "properties", "spring-security", "struts-xml");
        }).doesNotThrowAnyException();
    }
}
