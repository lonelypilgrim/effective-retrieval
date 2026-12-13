package io.effective.retrieval.core.runtime.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Feature 272 (T006) — {@link StructuralAttributeRegistry} aggregation + fail-fast semantics. */
class StructuralAttributeRegistryTest {

    private static PluginDescriptor descriptor(String id, List<String> kinds, List<StructuralAttribute> attrs) {
        return new PluginDescriptor(id, "1", List.of(), List.of(), kinds, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), attrs);
    }

    @Test
    void aggregatesAttributesByKind() {
        StructuralAttribute name = new StructuralAttribute(
                "java.class", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute annotations = new StructuralAttribute(
                "java.class", "annotations", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute key = new StructuralAttribute(
                "config.property", "key", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        StructuralAttributeRegistry registry = StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(name, annotations)),
                        descriptor("props", List.of("config.property"), List.of(key))),
                Set.of("java.class", "config.property"));

        assertThat(registry.attributesFor("java.class")).containsExactlyInAnyOrder(name, annotations);
        assertThat(registry.attributesFor("config.property")).containsExactly(key);
        assertThat(registry.attributesFor("java.method")).isEmpty();
    }

    @Test
    void lookupReturnsTheDeclaration() {
        StructuralAttribute name = new StructuralAttribute(
                "java.class", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttributeRegistry registry = StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(name))), Set.of("java.class"));

        assertThat(registry.lookup("java.class", "name")).contains(name);
        assertThat(registry.lookup("java.class", "missing")).isEmpty();
        assertThat(registry.lookup("java.method", "name")).isEmpty();
    }

    @Test
    void isDeclaredForSomeKindIgnoresKind() {
        StructuralAttribute key = new StructuralAttribute(
                "config.property", "key", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttributeRegistry registry = StructuralAttributeRegistry.build(
                List.of(descriptor("props", List.of("config.property"), List.of(key))), Set.of("config.property"));

        assertThat(registry.isDeclaredForSomeKind("key")).isTrue();
        assertThat(registry.isDeclaredForSomeKind("nonexistent")).isFalse();
    }

    @Test
    void projectionExposesCoreApiRecordsByKind() {
        StructuralAttribute name = new StructuralAttribute(
                "java.class", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttributeRegistry registry = StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(name))), Set.of("java.class"));

        Map<String, List<StructuralAttribute>> projection = registry.projection();
        assertThat(projection).containsOnlyKeys("java.class");
        assertThat(projection.get("java.class")).containsExactly(name);
    }

    @Test
    void identicalRedeclarationAcrossPluginsIsAllowed() {
        StructuralAttribute a = new StructuralAttribute(
                "db.table", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute b = new StructuralAttribute(
                "db.table", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        StructuralAttributeRegistry registry = StructuralAttributeRegistry.build(
                List.of(descriptor("p1", List.of("db.table"), List.of(a)),
                        descriptor("p2", List.of("db.table"), List.of(b))),
                Set.of("db.table"));

        assertThat(registry.attributesFor("db.table")).containsExactly(a);
    }

    @Test
    void conflictingCardinalityFailsFastWithStableCode() {
        StructuralAttribute single = new StructuralAttribute(
                "db.table", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute multi = new StructuralAttribute(
                "db.table", "name", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("p1", List.of("db.table"), List.of(single)),
                        descriptor("p2", List.of("db.table"), List.of(multi))),
                Set.of("db.table")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_CONFLICT)
                .hasMessageContaining("db.table")
                .hasMessageContaining("name");
    }

    @Test
    void conflictingMatchStyleFailsFast() {
        StructuralAttribute glob = new StructuralAttribute(
                "java.field", "visibility", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute exact = new StructuralAttribute(
                "java.field", "visibility", Cardinality.SINGLE, MatchStyle.EXACT, Confidence.EXACT);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("p1", List.of("java.field"), List.of(glob)),
                        descriptor("p2", List.of("java.field"), List.of(exact))),
                Set.of("java.field")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_CONFLICT);
    }

    @Test
    void conflictingConfidenceFailsFast() {
        StructuralAttribute exact = new StructuralAttribute(
                "java.class", "annotations", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT);
        StructuralAttribute inferred = new StructuralAttribute(
                "java.class", "annotations", Cardinality.MULTI, MatchStyle.GLOB, Confidence.INFERRED);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("p1", List.of("java.class"), List.of(exact)),
                        descriptor("p2", List.of("java.class"), List.of(inferred))),
                Set.of("java.class")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_CONFLICT);
    }

    @Test
    void unknownKindFailsFastWithStableCode() {
        StructuralAttribute attr = new StructuralAttribute(
                "java.unregistered", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(attr))),
                Set.of("java.class")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_UNKNOWN_KIND)
                .hasMessageContaining("java.unregistered");
    }

    @Test
    void reservedKindAttributeKeyFailsFast() {
        StructuralAttribute attr = new StructuralAttribute(
                "java.class", "kind", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(attr))),
                Set.of("java.class")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_ILLEGAL_KEY)
                .hasMessageContaining("kind");
    }

    @Test
    void attributeKeyWithDotFailsFast() {
        StructuralAttribute attr = new StructuralAttribute(
                "java.class", "package.name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(attr))),
                Set.of("java.class")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_ILLEGAL_KEY);
    }

    @Test
    void attributeKeyWithWildcardStarFailsFast() {
        StructuralAttribute attr = new StructuralAttribute(
                "java.class", "na*me", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(attr))),
                Set.of("java.class")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_ILLEGAL_KEY);
    }

    @Test
    void attributeKeyWithQuestionMarkFailsFast() {
        StructuralAttribute attr = new StructuralAttribute(
                "java.class", "na?me", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);

        assertThatThrownBy(() -> StructuralAttributeRegistry.build(
                List.of(descriptor("java", List.of("java.class"), List.of(attr))),
                Set.of("java.class")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(StructuralSearchDiagnosticCodes.ATTRIBUTE_ILLEGAL_KEY);
    }

    @Test
    void emptyDescriptorsYieldEmptyProjection() {
        StructuralAttributeRegistry registry = StructuralAttributeRegistry.build(List.of(), Set.of());
        assertThat(registry.projection()).isEmpty();
        assertThat(registry.attributesFor("java.class")).isEmpty();
        assertThat(registry.lookup("java.class", "name")).isEqualTo(Optional.empty());
        assertThat(registry.isDeclaredForSomeKind("name")).isFalse();
    }
}
