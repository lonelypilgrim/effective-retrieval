package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StructureProviderRegistryTest {

    @Test
    void groupsProvidersByEachSupportedKind() {
        StructureProvider multi = provider("p-multi", Set.of("java.class", "java.interface"));
        StructureProvider single = provider("p-single", Set.of("struts.action"));

        StructureProviderRegistry registry = new StructureProviderRegistry(List.of(multi, single));

        assertThat(registry.providersFor("java.class")).containsExactly(multi);
        assertThat(registry.providersFor("java.interface")).containsExactly(multi);
        assertThat(registry.providersFor("struts.action")).containsExactly(single);
    }

    @Test
    void ordersSameKindProvidersAscendingByPluginId() {
        StructureProvider z = provider("z-plugin", Set.of("mybatis.statement"));
        StructureProvider a = provider("a-plugin", Set.of("mybatis.statement"));
        StructureProvider m = provider("m-plugin", Set.of("mybatis.statement"));

        // Insertion order deliberately non-sorted to prove the registry sorts.
        StructureProviderRegistry registry = new StructureProviderRegistry(List.of(z, a, m));

        assertThat(registry.providersFor("mybatis.statement"))
                .extracting(StructureProvider::pluginId)
                .containsExactly("a-plugin", "m-plugin", "z-plugin");
    }

    @Test
    void returnsEmptyListForUnknownKind() {
        StructureProviderRegistry registry = new StructureProviderRegistry(
                List.of(provider("p", Set.of("java.class"))));

        assertThat(registry.providersFor("no.such.kind")).isEmpty();
        assertThat(registry.providersFor(null)).isEmpty();
    }

    @Test
    void serviceLoaderDiscoversNoCoreProviders() {
        // Core registers no StructureProvider (constitution §I); plugins do.
        // On the core-runtime test classpath none are registered, so discovery
        // is empty — proving core declares none and discovery is wired.
        StructureProviderRegistry registry = StructureProviderRegistry.fromServiceLoader();

        assertThat(registry.providersFor("java.class")).isEmpty();
    }

    private static StructureProvider provider(String pluginId, Set<String> kinds) {
        return new StructureProvider() {
            @Override
            public String pluginId() {
                return pluginId;
            }

            @Override
            public Set<String> supportedKinds() {
                return kinds;
            }

            @Override
            public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
                return List.of(StructureSection.of(pluginId, pluginId,
                        List.of(StructureSectionItem.of("item", "field", "value"))));
            }
        };
    }
}
