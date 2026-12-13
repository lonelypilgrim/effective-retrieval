package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 242 (FR-002/FR-003, D8/D9): unit coverage for the declaring-type resolution that maps a
 * bytecode-confirmed {@code (owner, name, descriptor)} to a project method artifact — the inheritance walk
 * (superclass-first, then interfaces), descriptor-precise overload disambiguation, and the external-exit /
 * unmapped no-retarget cases. These are exercised end-to-end by the integration test; here each rule is
 * asserted in isolation with hand-built artifacts (no bytecode needed).
 */
class JavaCallProjectIndexDeclaringMethodTest {

    private static Artifact type(String fqn, String kind, String superclass, List<String> interfaces) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (superclass != null) {
            fields.put(JavaArtifactFields.SUPERCLASS, superclass);
        }
        fields.put(JavaArtifactFields.INTERFACES, interfaces);
        return new Artifact("java." + kind + ":" + fqn, "java." + kind, "root", simple(fqn), fqn,
                "summary", "", null, fields, "test", "gen", List.of(evidence()));
    }

    private static Artifact method(String owner, String name, List<String> paramTypes) {
        String params = String.join(",", paramTypes);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.CONTAINING_TYPE, owner);
        List<Map<String, Object>> params2 = new ArrayList<>();
        for (String t : paramTypes) {
            params2.add(Map.of("name", "p", "type", t));
        }
        fields.put(JavaArtifactFields.PARAMETERS, params2);
        String qn = owner + "#" + name + "(" + params + ")";
        return new Artifact("java.method:" + qn, "java.method", "root", name, qn, "summary", "", null,
                fields, "test", "gen", List.of(evidence()));
    }

    private static Evidence evidence() {
        return new Evidence("test", "X.java", 1, 1, "x", "r", io.effective.retrieval.core.api.model.Confidence.EXACT);
    }

    private static String simple(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }

    @Test
    void ownerDeclaresMethodDirectly() {
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.A", "class", null, List.of()),
                method("com.ex.A", "go", List.of())));
        assertThat(index.declaringMethod("com.ex.A", "go", 0, "()V"))
                .map(Artifact::id).contains("java.method:com.ex.A#go()");
    }

    @Test
    void inheritedMethodResolvesToSuperclassDeclaration() {
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Base", "class", null, List.of()),
                method("com.ex.Base", "greet", List.of()),
                type("com.ex.Child", "class", "com.ex.Base", List.of())));
        // owner is the static receiver Child; greet is declared on Base.
        assertThat(index.declaringMethod("com.ex.Child", "greet", 0, "()V"))
                .map(Artifact::id).contains("java.method:com.ex.Base#greet()");
    }

    @Test
    void interfaceDefaultMethodResolvesThroughInterface() {
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Mixin", "interface", null, List.of()),
                method("com.ex.Mixin", "mix", List.of()),
                type("com.ex.Impl", "class", null, List.of("com.ex.Mixin"))));
        assertThat(index.declaringMethod("com.ex.Impl", "mix", 0, "()V"))
                .map(Artifact::id).contains("java.method:com.ex.Mixin#mix()");
    }

    @Test
    void diamondWithTwoDeclaringInterfacesRefusesToGuess() {
        // FR-003: two sibling interfaces both declare the method (no override resolves it) → no retarget.
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Left", "interface", null, List.of()),
                method("com.ex.Left", "act", List.of()),
                type("com.ex.Right", "interface", null, List.of()),
                method("com.ex.Right", "act", List.of()),
                type("com.ex.Impl", "class", null, List.of("com.ex.Left", "com.ex.Right"))));
        assertThat(index.declaringMethod("com.ex.Impl", "act", 0, "()V")).isEmpty();
    }

    @Test
    void singleInterfaceAmongSiblingsStillResolves() {
        // Only one sibling declares the method → unambiguous, resolves (no false "diamond").
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Marker", "interface", null, List.of()),
                type("com.ex.Mix", "interface", null, List.of()),
                method("com.ex.Mix", "act", List.of()),
                type("com.ex.Impl", "class", null, List.of("com.ex.Marker", "com.ex.Mix"))));
        assertThat(index.declaringMethod("com.ex.Impl", "act", 0, "()V"))
                .map(Artifact::id).contains("java.method:com.ex.Mix#act()");
    }

    @Test
    void externalSupertypeExitYieldsNoMatch() {
        // Child's superclass is an external type (no project artifact) → walk stops, no declaring method.
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Child", "class", "javax.servlet.http.HttpServlet", List.of())));
        assertThat(index.declaringMethod("com.ex.Child", "service", 0, "()V")).isEmpty();
    }

    @Test
    void overloadOnDeclaringTypeDisambiguatedByDescriptor() {
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Api", "class", null, List.of()),
                method("com.ex.Api", "foo", List.of("String")),
                method("com.ex.Api", "foo", List.of("Integer"))));
        assertThat(index.declaringMethod("com.ex.Api", "foo", 1, "(Ljava/lang/Integer;)V"))
                .map(Artifact::id).contains("java.method:com.ex.Api#foo(Integer)");
        assertThat(index.declaringMethod("com.ex.Api", "foo", 1, "(Ljava/lang/String;)V"))
                .map(Artifact::id).contains("java.method:com.ex.Api#foo(String)");
    }

    @Test
    void overloadUnresolvableByDescriptorYieldsNoMatch() {
        // Two same-arity overloads but the descriptor names a type matching NEITHER → no retarget.
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Api", "class", null, List.of()),
                method("com.ex.Api", "foo", List.of("String")),
                method("com.ex.Api", "foo", List.of("Integer"))));
        assertThat(index.declaringMethod("com.ex.Api", "foo", 1, "(Ljava/nio/file/Path;)V")).isEmpty();
    }

    @Test
    void descriptorParameterSimpleNamesParsesPrimitivesArraysAndObjects() {
        assertThat(JavaCallProjectIndex.descriptorParameterSimpleNames("()V")).isEmpty();
        assertThat(JavaCallProjectIndex.descriptorParameterSimpleNames("(I)V")).containsExactly("int");
        assertThat(JavaCallProjectIndex.descriptorParameterSimpleNames("(Ljava/lang/String;I)V"))
                .containsExactly("String", "int");
        assertThat(JavaCallProjectIndex.descriptorParameterSimpleNames("([Ljava/lang/String;)V"))
                .containsExactly("String");
        assertThat(JavaCallProjectIndex.descriptorParameterSimpleNames("(JZ[I)V"))
                .containsExactly("long", "boolean", "int");
        assertThat(JavaCallProjectIndex.descriptorParameterSimpleNames("(Lcom/ex/Outer$Inner;)V"))
                .containsExactly("Inner");
    }

    @Test
    void inheritedMethodResolvesAcrossMultipleSuperclassLevels() {
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Base", "class", null, List.of()),
                method("com.ex.Base", "deep", List.of()),
                type("com.ex.Mid", "class", "com.ex.Base", List.of()),
                type("com.ex.Leaf", "class", "com.ex.Mid", List.of())));
        assertThat(index.declaringMethod("com.ex.Leaf", "deep", 0, "()V"))
                .map(Artifact::id).contains("java.method:com.ex.Base#deep()");
    }

    @Test
    void superclassDeclarationWinsOverInterfaceOfSameMethod() {
        // Superclass chain is walked before interfaces (deterministic precedence).
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Base", "class", null, List.of()),
                method("com.ex.Base", "act", List.of()),
                type("com.ex.Mixin", "interface", null, List.of()),
                method("com.ex.Mixin", "act", List.of()),
                type("com.ex.Impl", "class", "com.ex.Base", List.of("com.ex.Mixin"))));
        assertThat(index.declaringMethod("com.ex.Impl", "act", 0, "()V"))
                .map(Artifact::id).contains("java.method:com.ex.Base#act()");
    }

    @Test
    void genericParameterErasesToSimpleNameForDescriptorMatch() {
        // Source param "List<String>" erases to "List"; descriptor Ljava/util/List; → "List". They match.
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Api", "class", null, List.of()),
                method("com.ex.Api", "consume", List.of("List<String>")),
                method("com.ex.Api", "consume", List.of("Integer"))));
        assertThat(index.declaringMethod("com.ex.Api", "consume", 1, "(Ljava/util/List;)V"))
                .map(Artifact::id).contains("java.method:com.ex.Api#consume(List<String>)");
    }

    @Test
    void multiParameterDescriptorDisambiguatesOverload() {
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.Api", "class", null, List.of()),
                method("com.ex.Api", "m", List.of("String", "int")),
                method("com.ex.Api", "m", List.of("int", "String"))));
        assertThat(index.declaringMethod("com.ex.Api", "m", 2, "(Ljava/lang/String;I)V"))
                .map(Artifact::id).contains("java.method:com.ex.Api#m(String,int)");
        assertThat(index.declaringMethod("com.ex.Api", "m", 2, "(ILjava/lang/String;)V"))
                .map(Artifact::id).contains("java.method:com.ex.Api#m(int,String)");
    }

    @Test
    void arityMismatchIsNotResolved() {
        // A same-named method with a different arity must NOT be matched (arity is part of the key).
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.A", "class", null, List.of()),
                method("com.ex.A", "go", List.of("String"))));
        assertThat(index.declaringMethod("com.ex.A", "go", 0, "()V")).isEmpty();
    }

    @Test
    void unknownOwnerYieldsNoMatch() {
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.A", "class", null, List.of()), method("com.ex.A", "go", List.of())));
        assertThat(index.declaringMethod("com.ex.Nope", "go", 0, "()V")).isEmpty();
    }

    @Test
    void boundedWalkDoesNotInfiniteLoopOnCyclicSupertypes() {
        // Pathological cyclic supertype refs must terminate (visited-set bound).
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.of(
                type("com.ex.A", "class", "com.ex.B", List.of()),
                type("com.ex.B", "class", "com.ex.A", List.of())));
        Optional<Artifact> result = index.declaringMethod("com.ex.A", "nope", 0, "()V");
        assertThat(result).isEmpty();
    }
}
