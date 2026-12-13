package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T014/T015) — the runtime factory builds the {@link io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry}
 * from the loaded plugins' {@code structuralAttributes()} and exposes its projection; an unknown-kind
 * declaration fails fast at boot (no project index required).
 */
class StructuralAttributeWiringTest {

    private static PluginDescriptor buildDescriptor(List<StructuralAttribute> attributes) {
        return new PluginDescriptor("wiring-fixture", "0.1.0", List.of(), List.of(),
                List.of("widget.kind"), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), attributes);
    }

    private static RetrievalPlugin plugin(List<StructuralAttribute> attributes) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return buildDescriptor(attributes);
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> List.of(new Artifact("widget.kind:w1", "widget.kind",
                        "root", "Widget", "Widget", "Widget", "Widget", "Widget.java:L1", Map.of(),
                        "wiring-fixture", "gen", List.of(new Evidence("wiring-fixture", "Widget.java",
                        1, 1, "Widget", "fixture", Confidence.EXACT)))));
            }
        };
    }

    @Test
    void factoryBuildsRegistryProjectionFromPluginDeclarations() {
        StructuralAttribute label = new StructuralAttribute("widget.kind", "label",
                Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin(List.of(label))));

        Map<String, List<StructuralAttribute>> projection =
                factory.structuralAttributeRegistry().projection();
        assertThat(projection).containsOnlyKeys("widget.kind");
        assertThat(projection.get("widget.kind")).containsExactly(label);
    }

    @Test
    void unknownKindDeclarationFailsFastAtFactoryConstruction() {
        StructuralAttribute bad = new StructuralAttribute("widget.unregistered", "label",
                Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        assertThatThrownBy(() -> RetrievalRuntimeFactory.withPlugins(List.of(plugin(List.of(bad)))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_UNKNOWN_KIND)
                .hasMessageContaining("widget.unregistered");
    }

    @Test
    void noStructuralDeclarationsYieldsEmptyProjection() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin(List.of())));
        assertThat(factory.structuralAttributeRegistry().projection()).isEmpty();
    }
}
