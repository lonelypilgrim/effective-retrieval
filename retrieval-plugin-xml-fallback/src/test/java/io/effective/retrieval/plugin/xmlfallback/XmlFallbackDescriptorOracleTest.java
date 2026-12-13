package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import org.junit.jupiter.api.Test;
class XmlFallbackDescriptorOracleTest {
    @Test
    void descriptorDeclaresKindStructuralAttributesAndDiagnostics() {
        var descriptor = new XmlFallbackRetrievalPlugin().descriptor();
        assertThat(descriptor.id()).isEqualTo("xml-fallback");
        assertThat(descriptor.artifactKinds()).containsExactly("xml.element");
        assertThat(descriptor.linkTypes()).isEmpty();
        assertThat(descriptor.diagnostics()).containsExactlyInAnyOrder(
                "xml-fallback.parse_error", "xml-fallback.file_too_large",
                "xml-fallback.element_cap", "xml-fallback.malformed_settings");
        assertThat(descriptor.structuralAttributes()).hasSize(2);
        assertThat(descriptor.structuralAttributes()).anySatisfy(a -> {
            assertThat(a.kind()).isEqualTo("xml.element");
            assertThat(a.attribute()).isEqualTo("tag");
            assertThat(a.cardinality()).isEqualTo(Cardinality.SINGLE);
            assertThat(a.matchStyle()).isEqualTo(MatchStyle.GLOB);
            assertThat(a.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        assertThat(descriptor.structuralAttributes()).anySatisfy(a -> {
            assertThat(a.attribute()).isEqualTo("attributeNames");
            assertThat(a.cardinality()).isEqualTo(Cardinality.MULTI);
            assertThat(a.matchStyle()).isEqualTo(MatchStyle.GLOB);
            assertThat(a.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
    }
}
