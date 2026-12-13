package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T009 / C5–C7, INV-R1, H-1, H-3) — the deterministic, plugin-contributed entrypoint-kind
 * registry. Mirrors {@code EdgeTypeRegistry}: identical re-declaration is legal, a same-kind/different-chain
 * conflict fails fast, and chain links are format-validated (non-blank + namespaced) WITHOUT coupling to a
 * link-type registry.
 */
class EntrypointKindRegistryTest {

    private static RetrievalPlugin plugin(EntrypointKindDeclaration... declarations) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("p" + System.identityHashCode(this), "0.1.0", List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(declarations);
            }
        };
    }

    @Test
    void buildAggregatesExactKindToChainMap() {
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("spring.endpoint",
                        List.of("spring.endpoint.handled_by"))),
                plugin(new EntrypointKindDeclaration("web.mapping",
                        List.of("web.routes_to", "web.handled_by"))),
                plugin(new EntrypointKindDeclaration("scheduling.scheduled_method",
                                List.of("scheduling.runs")),
                        new EntrypointKindDeclaration("scheduling.quartz_job", List.of("scheduling.runs")))));

        assertThat(registry.isEntrypointKind("spring.endpoint")).isTrue();
        assertThat(registry.handlerChain("spring.endpoint")).containsExactly("spring.endpoint.handled_by");
        assertThat(registry.handlerChain("web.mapping")).containsExactly("web.routes_to", "web.handled_by");
        assertThat(registry.handlerChain("scheduling.scheduled_method")).containsExactly("scheduling.runs");
        assertThat(registry.handlerChain("scheduling.quartz_job")).containsExactly("scheduling.runs");
    }

    @Test
    void buildIsDeterministicRegardlessOfPluginOrder() {
        RetrievalPlugin a = plugin(new EntrypointKindDeclaration("a.kind", List.of("a.link")));
        RetrievalPlugin b = plugin(new EntrypointKindDeclaration("b.kind", List.of("b.link")));
        EntrypointKindRegistry ab = EntrypointKindRegistry.build(List.of(a, b));
        EntrypointKindRegistry ba = EntrypointKindRegistry.build(List.of(b, a));
        assertThat(ab.kinds()).containsExactly("a.kind", "b.kind");
        assertThat(ba.kinds()).containsExactly("a.kind", "b.kind");
    }

    @Test
    void identicalReDeclarationOfSameKindAndChainIsLegal() {
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("dup.kind", List.of("x.link"))),
                plugin(new EntrypointKindDeclaration("dup.kind", List.of("x.link")))));
        assertThat(registry.kinds()).containsExactly("dup.kind");
        assertThat(registry.handlerChain("dup.kind")).containsExactly("x.link");
    }

    @Test
    void sameKindWithDifferentChainFailsFast() {
        assertThatThrownBy(() -> EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("dup.kind", List.of("x.link"))),
                plugin(new EntrypointKindDeclaration("dup.kind", List.of("y.link"))))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dup.kind");
    }

    @Test
    void nonNamespacedKindRejectedAtBuild() {
        assertThatThrownBy(() -> EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("NotNamespaced", List.of("x.link"))))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blankChainLinkRejectedAtBuild() {
        assertThatThrownBy(() -> EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("k.x", List.of("   "))))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("k.x");
    }

    @Test
    void nonNamespacedChainLinkRejectedAtBuild() {
        assertThatThrownBy(() -> EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("k.x", List.of("nodot"))))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("k.x");
    }

    @Test
    void unregisteredLinkTypeIsNotChecked() {
        // A namespaced-but-unknown link type is FORMAT-valid; the registry does NOT couple to a link-type
        // registry (H-3) — it accepts it.
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("k.x", List.of("totally.unregistered")))));
        assertThat(registry.handlerChain("k.x")).containsExactly("totally.unregistered");
    }

    @Test
    void pluginContributingNothingAddsNothing() {
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(
                plugin(),
                plugin(new EntrypointKindDeclaration("only.kind", List.of()))));
        assertThat(registry.kinds()).containsExactly("only.kind");
    }

    @Test
    void selfEmptyChainIsRecognizedKindWithEmptyChain() {
        // SELF (empty chain) is a general registry capability; asserted via a synthetic kind since the
        // annotation-entrypoint plugin no longer registers SELF (post-impl H1 uses a handled_by chain).
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("synthetic.self", List.of()))));
        assertThat(registry.isEntrypointKind("synthetic.self")).isTrue();
        assertThat(registry.handlerChain("synthetic.self")).isEmpty();
    }

    @Test
    void emptyRegistryRecognizesNoKind() {
        assertThat(EntrypointKindRegistry.empty().isEntrypointKind("spring.endpoint")).isFalse();
        assertThat(EntrypointKindRegistry.empty().handlerChain("spring.endpoint")).isEmpty();
        assertThat(EntrypointKindRegistry.empty().kinds()).isEmpty();
    }

    @Test
    void unknownKindHasEmptyChainAndIsNotAnEntrypoint() {
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(
                plugin(new EntrypointKindDeclaration("known.kind", List.of("a.b")))));
        assertThat(registry.isEntrypointKind("unknown.kind")).isFalse();
        assertThat(registry.handlerChain("unknown.kind")).isEmpty();
    }
}
