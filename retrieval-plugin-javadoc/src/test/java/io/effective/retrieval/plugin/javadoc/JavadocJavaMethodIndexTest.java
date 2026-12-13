package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T025 (FR-009/FR-010, research R4) — the erased-key index over a snapshot of java.method/java.class
 * (+ javadoc.*): methodsFor(key) returns size 0/1/&gt;1 buckets sorted by id (exact ordered lists),
 * typeByFqn returns the unique java.class or empty, non-matching key → empty. No runtime java-source dep.
 */
class JavadocJavaMethodIndexTest {

    private Artifact javaMethod(String qualifiedName) {
        return artifact("java.method:" + qualifiedName, "java.method", qualifiedName);
    }

    private Artifact javaClass(String fqn) {
        return artifact("java.class:" + fqn, "java.class", fqn);
    }

    private Artifact artifact(String id, String kind, String qualifiedName) {
        Evidence e = new Evidence("java-source", "src/main/java/x.java", 1, 1, "", "r", Confidence.EXACT);
        return new Artifact(id, kind, "root", "n", qualifiedName, "s", "t", "src/main/java/x.java",
                java.util.Map.of(), "java-source", "g", List.of(e));
    }

    @Test
    void methodKeyNormalizesSourceParamsTheSameWayAsAnchors() {
        // save(List<Patient>) source → key save(List); tag(String...) → tag(String[]).
        assertThat(JavadocJavaMethodIndex.methodKeyFromQualifiedName("p.T#save(List<Patient>)"))
                .isEqualTo("p.T#save(List)");
        assertThat(JavadocJavaMethodIndex.methodKeyFromQualifiedName("p.T#tag(String...)"))
                .isEqualTo("p.T#tag(String[])");
        assertThat(JavadocJavaMethodIndex.methodKeyFromQualifiedName("p.T#handle(Outer.Inner)"))
                .isEqualTo("p.T#handle(Inner)");
    }

    @Test
    void zeroOneAndManyOutcomeBuckets() {
        Artifact unique = javaMethod("p.T#greet(String)");
        Artifact collideA = javaMethod("p.T#foo(Outer.Inner)");
        Artifact collideB = javaMethod("p.T#foo(Other.Inner)");
        JavadocJavaMethodIndex index = JavadocJavaMethodIndex.from(List.of(collideB, collideA, unique));

        // size 1
        assertThat(index.methodsFor("p.T#greet(String)")).containsExactly(unique);
        // size >1 — sorted by id (foo(Other.Inner) < foo(Outer.Inner) lexicographically)
        assertThat(index.methodsFor("p.T#foo(Inner)"))
                .extracting(Artifact::id)
                .containsExactly("java.method:p.T#foo(Other.Inner)", "java.method:p.T#foo(Outer.Inner)");
        // size 0
        assertThat(index.methodsFor("p.T#missing()")).isEmpty();
    }

    @Test
    void typeByFqnReturnsUniqueOrEmpty() {
        Artifact patient = javaClass("p.Patient");
        JavadocJavaMethodIndex index = JavadocJavaMethodIndex.from(List.of(patient));
        assertThat(index.typeByFqn("p.Patient")).contains(patient);
        assertThat(index.typeByFqn("p.Missing")).isEmpty();
    }

    @Test
    void dollarSeparatorNormalizedForTypeLookup() {
        Artifact inner = javaClass("p.Outer.Inner");
        JavadocJavaMethodIndex index = JavadocJavaMethodIndex.from(List.of(inner));
        // A javadoc target FQN using Outer$Inner resolves to the dotted java.class.
        assertThat(index.typeByFqn("p.Outer$Inner")).contains(inner);
    }

    @Test
    void nonMatchingKeyIsEmptyNotNull() {
        JavadocJavaMethodIndex index = JavadocJavaMethodIndex.from(List.of());
        assertThat(index.methodsFor(null)).isEmpty();
        assertThat(index.methodsFor("p.T#x()")).isEmpty();
        assertThat(index.typeByFqn(null)).isEmpty();
    }
}
