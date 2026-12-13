package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 178 (T009/US1, FR-004a): the startup metadata-consistency check is PRODUCTION-REACHABLE via
 * the {@code RetrievalRuntimeFactory(List<RetrievalPlugin>)} constructor (reached by
 * {@code withPlugins(...)} — the same seam {@code localDefault()}/{@code create()} funnel through).
 * A good set builds clean; a conflicting-metadata set or a malformed declaration hard-fails with
 * {@link IllegalStateException}; {@code has_risk} co-declared with IDENTICAL metadata by 4 plugins
 * passes (multi-owner). Corpus-free.
 */
class EdgeTypeRegistryStartupConflictTest {

    @Test
    void goodPluginSetBuildsCleanAndStoresRegistry() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(
                pluginWithDeclarations("alpha", List.of(new EdgeTypeDeclaration("calls", "", "varies", 1))),
                pluginWithDeclarations("beta", List.of(new EdgeTypeDeclaration("beta.touches", "x", "EXACT", 1)))));
        assertThat(factory.edgeTypeRegistry()).isNotNull();
        assertThat(factory.edgeTypeRegistry().lookup("calls")).isPresent();
        assertThat(factory.edgeTypeRegistry().lookup("beta.touches")).isPresent();
    }

    @Test
    void conflictingConfidenceClassForSameNameThrowsAtConstruction() {
        assertThatThrownBy(() -> RetrievalRuntimeFactory.withPlugins(List.of(
                pluginWithDeclarations("alpha", List.of(new EdgeTypeDeclaration("shared", "", "EXACT", 1))),
                pluginWithDeclarations("beta", List.of(new EdgeTypeDeclaration("shared", "", "INFERRED", 1))))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("shared")
                .hasMessageContaining("CONFLICTING");
    }

    @Test
    void conflictingDescriptionForSameNameThrowsAtConstruction() {
        assertThatThrownBy(() -> RetrievalRuntimeFactory.withPlugins(List.of(
                pluginWithDeclarations("alpha", List.of(new EdgeTypeDeclaration("shared", "one", "varies", 1))),
                pluginWithDeclarations("beta", List.of(new EdgeTypeDeclaration("shared", "two", "varies", 1))))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("shared");
    }

    @Test
    void unknownConfidenceClassTokenThrowsAtConstruction() {
        assertThatThrownBy(() -> RetrievalRuntimeFactory.withPlugins(List.of(
                pluginWithDeclarations("alpha", List.of(new EdgeTypeDeclaration("calls", "", "PROBABLY", 1))))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PROBABLY");
    }

    @Test
    void invalidNamespacedNameThrowsAtConstruction() {
        // An uppercase/invalid namespaced name fails NamespacedName.requireValid during the build.
        assertThatThrownBy(() -> RetrievalRuntimeFactory.withPlugins(List.of(
                pluginWithDeclarations("alpha", List.of(new EdgeTypeDeclaration("Calls!", "", "varies", 1))))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hasRiskCoDeclaredByFourPluginsWithIdenticalMetadataDoesNotThrow() {
        EdgeTypeDeclaration hasRisk = new EdgeTypeDeclaration("has_risk", "", "varies", 1);
        assertThatCode(() -> {
            RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(
                    pluginWithDeclarations("java-source", List.of(hasRisk)),
                    pluginWithDeclarations("properties", List.of(hasRisk)),
                    pluginWithDeclarations("spring-security", List.of(hasRisk)),
                    pluginWithDeclarations("struts-xml", List.of(hasRisk))));
            assertThat(factory.edgeTypeRegistry().lookup("has_risk")).isPresent();
            assertThat(factory.edgeTypeRegistry().lookup("has_risk").orElseThrow().owningPlugins())
                    .containsExactly("java-source", "properties", "spring-security", "struts-xml");
        }).doesNotThrowAnyException();
    }

    @Test
    void emptyPluginSetBuildsAManualAwareRegistry() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of());
        assertThat(factory.edgeTypeRegistry()).isNotNull();
        assertThat(factory.edgeTypeRegistry().isKnownType("manual.legacy")).isTrue();
        assertThat(factory.edgeTypeRegistry().knownTypes()).isEmpty();
    }

    private static RetrievalPlugin pluginWithDeclarations(String id, List<EdgeTypeDeclaration> declarations) {
        List<String> linkTypes = declarations.stream().map(EdgeTypeDeclaration::name).toList();
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "1", List.of(), List.of(), List.of(), linkTypes, List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        declarations);
            }
        };
    }
}
