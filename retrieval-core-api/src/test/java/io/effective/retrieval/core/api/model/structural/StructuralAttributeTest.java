package io.effective.retrieval.core.api.model.structural;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import org.junit.jupiter.api.Test;

/** Feature 272 (T002) — {@link StructuralAttribute} record validation + equality semantics. */
class StructuralAttributeTest {

    @Test
    void retainsAllComponentsExactly() {
        StructuralAttribute attribute = new StructuralAttribute(
                "java.method", "parameterTypes", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT);
        assertThat(attribute.kind()).isEqualTo("java.method");
        assertThat(attribute.attribute()).isEqualTo("parameterTypes");
        assertThat(attribute.cardinality()).isEqualTo(Cardinality.MULTI);
        assertThat(attribute.matchStyle()).isEqualTo(MatchStyle.GLOB);
        assertThat(attribute.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void fiveArgConstructorPreservesNonExactConfidence() {
        StructuralAttribute enriched = new StructuralAttribute(
                "java.class", "annotations", Cardinality.MULTI, MatchStyle.GLOB, Confidence.INFERRED);
        assertThat(enriched.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void fourArgOverloadDefaultsConfidenceToExact() {
        StructuralAttribute attribute = new StructuralAttribute(
                "config.property", "key", Cardinality.SINGLE, MatchStyle.GLOB);
        assertThat(attribute.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void rejectsBlankKind() {
        assertThatThrownBy(() -> new StructuralAttribute(
                "  ", "key", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kind");
    }

    @Test
    void rejectsNullKind() {
        assertThatThrownBy(() -> new StructuralAttribute(
                null, "key", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kind");
    }

    @Test
    void rejectsBlankAttribute() {
        assertThatThrownBy(() -> new StructuralAttribute(
                "java.method", "", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("attribute");
    }

    @Test
    void rejectsNullCardinality() {
        assertThatThrownBy(() -> new StructuralAttribute(
                "java.method", "key", null, MatchStyle.GLOB, Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cardinality");
    }

    @Test
    void rejectsNullMatchStyle() {
        assertThatThrownBy(() -> new StructuralAttribute(
                "java.method", "key", Cardinality.SINGLE, null, Confidence.EXACT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("matchStyle");
    }

    @Test
    void identicalDeclarationsAreEqualForRedeclarationSemantics() {
        StructuralAttribute a = new StructuralAttribute(
                "db.table", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute b = new StructuralAttribute(
                "db.table", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        assertThat(a).isEqualTo(b);
        assertThat(a.hashCode()).isEqualTo(b.hashCode());
    }

    @Test
    void declarationsDifferingInCardinalityAreNotEqual() {
        StructuralAttribute single = new StructuralAttribute(
                "db.table", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute multi = new StructuralAttribute(
                "db.table", "name", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT);
        assertThat(single).isNotEqualTo(multi);
    }
}
