package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T020) — the java-source descriptor declares the exact structural-attribute set per kind
 * from {@code plugin-sdk-structural-attribute.md}: class-like kinds share five attributes; record adds
 * {@code parameterTypes}; method/constructor add the signature set (method ALSO {@code returnType});
 * field carries the non-signature set. All confidence=EXACT.
 */
class JavaStructuralAttributesDeclarationTest {

    private static final List<StructuralAttribute> DECLARED =
            new JavaSourceRetrievalPlugin().descriptor().structuralAttributes();

    private Map<String, StructuralAttribute> forKind(String kind) {
        return DECLARED.stream()
                .filter(a -> a.kind().equals(kind))
                .collect(Collectors.toMap(StructuralAttribute::attribute, a -> a));
    }

    @Test
    void allDeclarationsAreExactConfidence() {
        assertThat(DECLARED).allMatch(a -> a.confidence() == Confidence.EXACT);
    }

    @Test
    void classLikeKindsShareTheFiveAttributeSet() {
        for (String kind : List.of("java.class", "java.interface", "java.enum", "java.annotation")) {
            Map<String, StructuralAttribute> attrs = forKind(kind);
            assertThat(attrs.keySet())
                    .containsExactlyInAnyOrder("name", "packageName", "annotations", "modifiers", "visibility");
            assertThat(attrs.get("name"))
                    .isEqualTo(new StructuralAttribute(kind, "name", Cardinality.SINGLE, MatchStyle.GLOB));
            assertThat(attrs.get("annotations"))
                    .isEqualTo(new StructuralAttribute(kind, "annotations", Cardinality.MULTI, MatchStyle.GLOB));
            assertThat(attrs.get("modifiers"))
                    .isEqualTo(new StructuralAttribute(kind, "modifiers", Cardinality.MULTI, MatchStyle.EXACT));
            assertThat(attrs.get("visibility"))
                    .isEqualTo(new StructuralAttribute(kind, "visibility", Cardinality.SINGLE, MatchStyle.EXACT));
        }
    }

    @Test
    void recordAlsoDeclaresParameterTypes() {
        Map<String, StructuralAttribute> attrs = forKind("java.record");
        assertThat(attrs.keySet()).containsExactlyInAnyOrder(
                "name", "packageName", "annotations", "modifiers", "visibility", "parameterTypes");
        assertThat(attrs.get("parameterTypes"))
                .isEqualTo(new StructuralAttribute("java.record", "parameterTypes", Cardinality.MULTI, MatchStyle.GLOB));
    }

    @Test
    void methodDeclaresSignatureSetIncludingReturnType() {
        Map<String, StructuralAttribute> attrs = forKind("java.method");
        assertThat(attrs.keySet()).containsExactlyInAnyOrder(
                "containingType", "parameterTypes", "returnType", "throwsTypes", "annotations",
                "modifiers", "visibility");
        assertThat(attrs.get("containingType"))
                .isEqualTo(new StructuralAttribute("java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB));
        assertThat(attrs.get("parameterTypes"))
                .isEqualTo(new StructuralAttribute("java.method", "parameterTypes", Cardinality.MULTI, MatchStyle.GLOB));
        assertThat(attrs.get("returnType"))
                .isEqualTo(new StructuralAttribute("java.method", "returnType", Cardinality.SINGLE, MatchStyle.GLOB));
    }

    @Test
    void constructorDeclaresSignatureSetWithoutReturnType() {
        Map<String, StructuralAttribute> attrs = forKind("java.constructor");
        assertThat(attrs.keySet()).containsExactlyInAnyOrder(
                "containingType", "parameterTypes", "throwsTypes", "annotations", "modifiers", "visibility");
        assertThat(attrs).doesNotContainKey("returnType");
    }

    @Test
    void fieldDeclaresTheNonSignatureSet() {
        Map<String, StructuralAttribute> attrs = forKind("java.field");
        assertThat(attrs.keySet())
                .containsExactlyInAnyOrder("containingType", "annotations", "modifiers", "visibility", "value");
        assertThat(attrs.get("value"))
                .isEqualTo(new StructuralAttribute("java.field", "value", Cardinality.SINGLE, MatchStyle.GLOB));
        assertThat(attrs).doesNotContainKey("parameterTypes");
    }
}
