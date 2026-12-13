package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-017 / T007) — 180 OWNS the link-policy registry validation (178 ships NO runtime
 * diagnostic). Every {@code understand}/{@code modify} edge-type name must be a KNOWN registry type built
 * from the real production plugin descriptors; an injected bogus name must fail the check fast.
 */
class RelatedExpansionPolicyRegistryCheckTest {

    private static EdgeTypeRegistry productionRegistry() {
        List<PluginDescriptor> descriptors = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
        return EdgeTypeRegistry.build(descriptors, new SchemaRegistry());
    }

    @Test
    void everyPolicyEdgeTypeIsKnownToTheRegistry() {
        EdgeTypeRegistry registry = productionRegistry();
        RelatedExpansionPolicy policy = new RelatedExpansionPolicy();
        // Must NOT throw — all understand+modify keys are declared.
        policy.validate(registry);
        for (RelatedIntent intent : RelatedIntent.values()) {
            for (String edgeType : policy.policy(intent).keySet()) {
                assertThat(registry.isKnownType(edgeType))
                        .as("policy edge type %s for intent %s is a known registry type", edgeType, intent)
                        .isTrue();
            }
        }
    }

    @Test
    void anUndeclaredEdgeTypeFailsTheCheckFast() {
        EdgeTypeRegistry registry = productionRegistry();
        // An empty stand-in registry knows nothing, so every real policy key is "undeclared" → fast failure.
        EdgeTypeRegistry empty = EdgeTypeRegistry.build(List.of(), new SchemaRegistry());
        assertThatThrownBy(() -> new RelatedExpansionPolicy().validate(empty))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not declared");
        // Sanity: the real registry validation still passes for the same policy.
        new RelatedExpansionPolicy().validate(registry);
    }
}
