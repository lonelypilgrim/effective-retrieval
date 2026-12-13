package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.plugin.java.JavaArtifactFields;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 202 (T004) — unit tests for {@link JpaTypeUsageResolver}: generic/array/varargs unwrap and
 * import / same-package / wildcard qualification; an unresolvable simple name yields NO candidate (no guess).
 */
class JpaTypeUsageResolverTest {

    private static Artifact declaringClass(String packageName, Map<String, List<String>> imports) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put(JavaArtifactFields.PACKAGE_NAME, packageName);
        fields.put(JavaArtifactFields.IMPORTS, imports);
        Evidence evidence = new Evidence("test", "Foo.java", 1, 1, "Foo", "Foo", Confidence.EXACT);
        return new Artifact("java.class:" + packageName + ".Foo", "java.class", "module",
                "Foo", packageName + ".Foo", "Java class", "Foo", "Foo.java", fields, "test", "gen-1",
                List.of(evidence));
    }

    private static Map<String, List<String>> imports(List<String> normal, List<String> wildcard) {
        return Map.of("normal", normal, "static", List.of(), "wildcard", wildcard);
    }

    @Test
    void elementSimpleNamesUnwrapsGenericsArraysVarargs() {
        // The container type AND each generic argument are member type references (the entity-id gate in the
        // extractor filters non-entity containers like List/Map/Optional, so surfacing them is harmless and
        // keeps the unwrap total — every named type is a candidate).
        assertThat(JpaTypeUsageResolver.elementSimpleNames("List<PatientIdentifier>"))
                .containsExactly("List", "PatientIdentifier");
        assertThat(JpaTypeUsageResolver.elementSimpleNames("Map<String, PatientIdentifier>"))
                .containsExactly("Map", "String", "PatientIdentifier");
        assertThat(JpaTypeUsageResolver.elementSimpleNames("Optional<PatientIdentifier>"))
                .containsExactly("Optional", "PatientIdentifier");
        assertThat(JpaTypeUsageResolver.elementSimpleNames("PatientIdentifier[]"))
                .containsExactly("PatientIdentifier");
        assertThat(JpaTypeUsageResolver.elementSimpleNames("PatientIdentifier..."))
                .containsExactly("PatientIdentifier");
        assertThat(JpaTypeUsageResolver.elementSimpleNames("List<? extends PatientIdentifier>"))
                .containsExactly("List", "PatientIdentifier");
    }

    @Test
    void elementSimpleNamesFlattensNestedGenericsAndSuperBound() {
        assertThat(JpaTypeUsageResolver.elementSimpleNames("List<Map<String, PatientIdentifier>>"))
                .containsExactly("List", "Map", "String", "PatientIdentifier");
        assertThat(JpaTypeUsageResolver.elementSimpleNames("List<? super PatientIdentifier>"))
                .containsExactly("List", "PatientIdentifier");
        assertThat(JpaTypeUsageResolver.elementSimpleNames("PatientIdentifier[][]"))
                .containsExactly("PatientIdentifier");
    }

    @Test
    void elementSimpleNamesHandlesBlankAndNull() {
        assertThat(JpaTypeUsageResolver.elementSimpleNames(null)).isEmpty();
        assertThat(JpaTypeUsageResolver.elementSimpleNames("")).isEmpty();
        assertThat(JpaTypeUsageResolver.elementSimpleNames("   ")).isEmpty();
    }

    @Test
    void candidateFqcnsDedupAcrossMixedReferences() {
        Artifact foo = declaringClass("com.x.model", imports(List.of(), List.of()));
        // PatientIdentifier appears as both the array element and the generic arg -> one candidate.
        assertThat(JpaTypeUsageResolver.forDeclaringClass(foo)
                .candidateFqcns("List<PatientIdentifier>"))
                .containsExactly("com.x.model.List", "com.x.model.PatientIdentifier");
    }

    @Test
    void elementSimpleNamesDropsPrimitivesAndVoid() {
        assertThat(JpaTypeUsageResolver.elementSimpleNames("void")).isEmpty();
        assertThat(JpaTypeUsageResolver.elementSimpleNames("int")).isEmpty();
        assertThat(JpaTypeUsageResolver.elementSimpleNames("Map<String, int>"))
                .containsExactly("Map", "String");
    }

    @Test
    void explicitNormalImportShadowsSamePackageAndWildcard() {
        Artifact foo = declaringClass("com.x.dao",
                imports(List.of("com.x.model.PatientIdentifier"), List.of("com.other.*")));
        // A single-type import is authoritative (JLS §6.5.5/§7.5): it SHADOWS the same-package type and any
        // wildcard import. Even though com.x.dao.PatientIdentifier (same package) and
        // com.other.PatientIdentifier (wildcard) are syntactically possible names, the compiler binds the
        // imported type — and so must we. Returning the same-package/wildcard alternatives here would let a
        // shadowing import forge a FALSE edge to a same-package indexed entity (FR-004 precision).
        assertThat(JpaTypeUsageResolver.forDeclaringClass(foo).candidateFqcns("PatientIdentifier"))
                .containsExactly("com.x.model.PatientIdentifier");
    }

    @Test
    void qualifiesViaSamePackageWhenNoImport() {
        Artifact foo = declaringClass("com.x.model", imports(List.of(), List.of()));
        assertThat(JpaTypeUsageResolver.forDeclaringClass(foo).candidateFqcns("PatientIdentifier"))
                .containsExactly("com.x.model.PatientIdentifier");
    }

    @Test
    void qualifiesViaWildcardImport() {
        Artifact foo = declaringClass("com.x.dao", imports(List.of(), List.of("com.x.model.*")));
        // same-package candidate first, then wildcard candidate — both are candidates, the index gates.
        assertThat(JpaTypeUsageResolver.forDeclaringClass(foo).candidateFqcns("PatientIdentifier"))
                .containsExactly("com.x.dao.PatientIdentifier", "com.x.model.PatientIdentifier");
    }

    @Test
    void alreadyQualifiedNameTakenVerbatim() {
        Artifact foo = declaringClass("com.x.dao", imports(List.of(), List.of()));
        assertThat(JpaTypeUsageResolver.forDeclaringClass(foo)
                .candidateFqcns("com.x.model.PatientIdentifier"))
                .containsExactly("com.x.model.PatientIdentifier");
    }

    @Test
    void unresolvableSimpleNameYieldsNoCandidate() {
        // No import, no package context -> nothing to qualify against -> no guess.
        Artifact foo = declaringClass("", imports(List.of(), List.of()));
        assertThat(JpaTypeUsageResolver.forDeclaringClass(foo).candidateFqcns("PatientIdentifier"))
                .isEmpty();
    }
}
