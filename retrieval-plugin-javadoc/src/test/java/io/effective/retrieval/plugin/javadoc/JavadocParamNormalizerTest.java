package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T013 (C1, FR-003/FR-009, research R4) — every final-simple-segment row applied IDENTICALLY to a
 * Javadoc-anchor input and the matching java-source input. Exact string equality per row.
 */
class JavadocParamNormalizerTest {

    @Test
    void importedSimpleName() {
        assertThat(JavadocParamNormalizer.normalize("org.example.Patient")).isEqualTo("Patient");
        assertThat(JavadocParamNormalizer.normalize("Patient")).isEqualTo("Patient");
    }

    @Test
    void primitiveUnchanged() {
        assertThat(JavadocParamNormalizer.normalize("int")).isEqualTo("int");
        assertThat(JavadocParamNormalizer.normalize("boolean")).isEqualTo("boolean");
    }

    @Test
    void genericDropped() {
        assertThat(JavadocParamNormalizer.normalize("java.util.List")).isEqualTo("List");
        assertThat(JavadocParamNormalizer.normalize("List<Patient>")).isEqualTo("List");
        assertThat(JavadocParamNormalizer.normalize("java.util.Map<String,Object>")).isEqualTo("Map");
    }

    @Test
    void varargsBecomeOneDimensionArray() {
        assertThat(JavadocParamNormalizer.normalize("java.lang.String...")).isEqualTo("String[]");
        assertThat(JavadocParamNormalizer.normalize("String...")).isEqualTo("String[]");
    }

    @Test
    void singleDimArray() {
        assertThat(JavadocParamNormalizer.normalize("int[]")).isEqualTo("int[]");
        assertThat(JavadocParamNormalizer.normalize("java.lang.String[]")).isEqualTo("String[]");
    }

    @Test
    void multiDimArrayDimensionCountNotCollapsed() {
        assertThat(JavadocParamNormalizer.normalize("int[][]")).isEqualTo("int[][]");
        assertThat(JavadocParamNormalizer.normalize("java.lang.String[][][]")).isEqualTo("String[][][]");
    }

    @Test
    void enclosingPathNestedTypeMatchesShortForm() {
        // The previously-broken row: anchor enclosing path AND source short form both → Inner.
        assertThat(JavadocParamNormalizer.normalize("org.example.PatientService.Outer.Inner"))
                .isEqualTo("Inner");
        assertThat(JavadocParamNormalizer.normalize("Outer.Inner")).isEqualTo("Inner");
        assertThat(JavadocParamNormalizer.normalize("Inner")).isEqualTo("Inner");
    }

    @Test
    void binaryDollarSeparatorNormalized() {
        assertThat(JavadocParamNormalizer.normalize("Outer$Inner")).isEqualTo("Inner");
        assertThat(JavadocParamNormalizer.normalize("pkg.Outer$Inner")).isEqualTo("Inner");
    }

    @Test
    void finalSegmentCollisionBothCollapseToInner() {
        // The distinctiveness-loss row — handled honestly by the ambiguity gate on the LINK side.
        assertThat(JavadocParamNormalizer.normalize("Outer.Inner")).isEqualTo("Inner");
        assertThat(JavadocParamNormalizer.normalize("Other.Inner")).isEqualTo("Inner");
    }

    @Test
    void arityIsPartOfTheKeyNotTheNormalizer() {
        // The normalizer is per-param; arity disambiguation lives in the method key (asserted here
        // via two distinct keys built from the same name).
        String one = JavadocJavaMethodIndex.methodKey("p.T", "m", java.util.List.of("String"));
        String two = JavadocJavaMethodIndex.methodKey("p.T", "m", java.util.List.of("String", "String"));
        assertThat(one).isEqualTo("p.T#m(String)");
        assertThat(two).isEqualTo("p.T#m(String,String)");
        assertThat(one).isNotEqualTo(two);
    }

    @Test
    void blankAndNullSafe() {
        assertThat(JavadocParamNormalizer.normalize(null)).isEmpty();
        assertThat(JavadocParamNormalizer.normalize("   ")).isEmpty();
    }
}
