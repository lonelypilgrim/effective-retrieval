package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 273 (CG1) — no-fabrication and honesty cases (US2 override gating + US3 resolution boundary,
 * source-only). The bytecode-confirmed path lives in {@link JavaInheritanceBytecodeConfirmedTest}. Each
 * no-fabrication rule (overload arity / param-type mismatch / type-variable / constructor / static /
 * super-side private / subtype-side private / cross-package package-private) is a DISTINCT test asserting
 * exactly ZERO overrides edges (not merely "no exception"). Honesty cases assert the exact diagnostic code,
 * severity, and details. All assertions are EXACT.
 */
class JavaInheritanceLinkExtractorEdgeTest {

    @TempDir
    Path projectRoot;

    private record Run(List<Link> links, LinkContext context) {
    }

    private Run run() {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new JavaInheritanceLinkExtractor().extract(context);
        return new Run(links, context);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static List<Link> ofType(List<Link> links, String type) {
        return links.stream().filter(l -> type.equals(l.type())).toList();
    }

    private static List<Diagnostic> diags(LinkContext ctx, String code) {
        return ctx.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    // ====================================================================================================
    // T003 — shared resolver, asserted via the END-TO-END minted type-level edge (no private API).
    // ====================================================================================================

    @Test
    void resolvesFullyQualifiedSupertypeName() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B extends com.acme.A {}\n");

        List<Link> e = ofType(run().links(), "extends");

        assertThat(e).extracting(Link::id).containsExactly(
                "java.class:com.acme.B:extends:java.class:com.acme.A");
    }

    @Test
    void resolvesSimpleNameInSamePackage() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B extends A {}\n");

        assertThat(ofType(run().links(), "extends")).extracting(Link::id).containsExactly(
                "java.class:com.acme.B:extends:java.class:com.acme.A");
    }

    @Test
    void resolvesSimpleNameViaImport() throws IOException {
        write("src/main/java/com/acme/base/A.java", "package com.acme.base;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\nimport com.acme.base.A;\npublic class B extends A {}\n");

        assertThat(ofType(run().links(), "extends")).extracting(Link::id).containsExactly(
                "java.class:com.acme.B:extends:java.class:com.acme.base.A");
    }

    @Test
    void ambiguousSimpleNameTakesHonestyPathNoGuess() throws IOException {
        // Two project-local Base classes in different packages; Sub (a third package) writes a bare `Base`
        // with no disambiguating import → ambiguous → no edge + diagnostic (never guess).
        write("src/main/java/com/acme/p1/Base.java", "package com.acme.p1;\npublic class Base {}\n");
        write("src/main/java/com/acme/p2/Base.java", "package com.acme.p2;\npublic class Base {}\n");
        write("src/main/java/com/acme/sub/Sub.java", "package com.acme.sub;\npublic class Sub extends Base {}\n");

        Run run = run();
        assertThat(ofType(run.links(), "extends")).isEmpty();
        List<Diagnostic> d = diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED);
        assertThat(d).hasSize(1);
        assertThat(d.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.get(0).details())
                .containsEntry("unresolvedName", "Base")
                .containsEntry("declaringArtifact", "java.class:com.acme.sub.Sub")
                .containsEntry("type", "extends");
    }

    // ====================================================================================================
    // US2 no-fabrication (T014–T022)
    // ====================================================================================================

    @Test
    void overloadDifferentArityDoesNotOverride() throws IOException {
        write("src/main/java/com/acme/Iface.java",
                "package com.acme;\npublic interface Iface {\n    void m();\n}\n");
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl implements Iface {\n"
                        + "    public void m() {}\n    public void m(int x) {}\n}\n");

        List<Link> o = ofType(run().links(), "overrides");
        assertThat(o).extracting(Link::id).containsExactly(
                "java.method:com.acme.Impl#m():overrides:java.method:com.acme.Iface#m()");
        assertThat(o).noneMatch(l -> l.sourceId().contains("#m(int)"));
    }

    @Test
    void paramTypeMismatchDoesNotOverride() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void f(String s) {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    public void f(Integer i) {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void typeVariableSuperParamDoesNotUnifyWithConcreteSubtypeParam() throws IOException {
        // Super declares h(T) (a type variable); subtype declares h(String). The normalized super signature
        // is `h(T)` and the subtype is `h(String)` → conservative no-unification rule → ZERO overrides.
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A<T> {\n    public void h(T t) {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A<String> {\n    public void h(String s) {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void constructorNeverOverrides() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public A(String s) {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    public B(String s) { super(s); }\n}\n");

        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void staticMethodHidesNotOverrides() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public static void s() {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    public static void s() {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void superSidePrivateMethodIsNeverOverridden() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    private void p() {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    public void p() {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void subtypeSidePrivateMethodOverridesNothing() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void m() {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    private void m() {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void crossPackagePackagePrivateSuperMemberIsNotOverridden() throws IOException {
        write("src/main/java/p1/A.java", "package p1;\npublic class A {\n    void k() {}\n}\n");
        write("src/main/java/p2/B.java", "package p2;\npublic class B extends p1.A {\n    public void k() {}\n}\n");

        // Type-level extends edge IS present (A is a project artifact); only the override is suppressed.
        assertThat(ofType(run().links(), "extends")).extracting(Link::id).containsExactly(
                "java.class:p2.B:extends:java.class:p1.A");
        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void samePackagePackagePrivateSuperMemberIsOverridden() throws IOException {
        // Control for the cross-package case: same package, package-private super method IS overridden.
        write("src/main/java/p1/A.java", "package p1;\npublic class A {\n    void k() {}\n}\n");
        write("src/main/java/p1/B.java", "package p1;\npublic class B extends A {\n    void k() {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).extracting(Link::id).containsExactly(
                "java.method:p1.B#k():overrides:java.method:p1.A#k()");
    }

    @Test
    void diamondTwoInterfacesResolvesToDeclaredOrderFirst() throws IOException {
        // C implements I1, I2 (in that order); both declare m(); the pinned walk (declared order at the same
        // level) picks I1.
        write("src/main/java/com/acme/I1.java",
                "package com.acme;\npublic interface I1 {\n    void m();\n}\n");
        write("src/main/java/com/acme/I2.java",
                "package com.acme;\npublic interface I2 {\n    void m();\n}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C implements I1, I2 {\n    public void m() {}\n}\n");

        List<Link> o = ofType(run().links(), "overrides");
        assertThat(o).extracting(Link::id).containsExactly(
                "java.method:com.acme.C#m():overrides:java.method:com.acme.I1#m()");
    }

    @Test
    void classSupertypeWinsOverInterfaceTie() throws IOException {
        // C extends A implements I; both declare m(); superclass-before-interfaces → A wins.
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void m() {}\n}\n");
        write("src/main/java/com/acme/I.java",
                "package com.acme;\npublic interface I {\n    void m();\n}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C extends A implements I {\n    public void m() {}\n}\n");

        List<Link> o = ofType(run().links(), "overrides");
        assertThat(o).extracting(Link::id).containsExactly(
                "java.method:com.acme.C#m():overrides:java.method:com.acme.A#m()");
    }

    // ====================================================================================================
    // US3 honesty — source-only (T024–T030d)
    // ====================================================================================================

    @Test
    void externalUnresolvableSupertypeAsmInactiveYieldsZeroEdgesPlusInfoDiagnostic() throws IOException {
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl extends SomeExternalBase {}\n");

        Run run = run();
        assertThat(run.links()).isEmpty();
        List<Diagnostic> d = diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED);
        assertThat(d).hasSize(1);
        assertThat(d.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.get(0).details())
                .containsEntry("unresolvedName", "SomeExternalBase")
                .containsEntry("declaringArtifact", "java.class:com.acme.Impl")
                .containsEntry("type", "extends");
    }

    @Test
    void explicitExtendsObjectYieldsZeroEdgesPlusDiagnostic() throws IOException {
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl extends Object {}\n");

        Run run = run();
        assertThat(ofType(run.links(), "extends")).isEmpty();
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED)).hasSize(1);
    }

    @Test
    void implicitObjectSuperclassMintsNoEdgeAndNoDiagnostic() throws IOException {
        write("src/main/java/com/acme/Plain.java", "package com.acme;\npublic class Plain {}\n");

        Run run = run();
        assertThat(run.links()).isEmpty();
        assertThat(run.context().diagnostics()).isEmpty();
    }

    @Test
    void genericErasureTargetsErasedSupertype() throws IOException {
        write("src/main/java/com/acme/Base.java", "package com.acme;\npublic class Base<T> {}\n");
        write("src/main/java/com/acme/C.java", "package com.acme;\npublic class C extends Base<String> {}\n");

        assertThat(ofType(run().links(), "extends")).extracting(Link::id).containsExactly(
                "java.class:com.acme.C:extends:java.class:com.acme.Base");
    }

    @Test
    void enumImplementsInterfaceMintsImplementsNoSpuriousExtendsOrDiagnostic() throws IOException {
        write("src/main/java/com/acme/Iface.java", "package com.acme;\npublic interface Iface {}\n");
        write("src/main/java/com/acme/E.java",
                "package com.acme;\npublic enum E implements Iface {\n    A, B;\n}\n");

        Run run = run();
        assertThat(ofType(run.links(), "implements")).extracting(Link::id).containsExactly(
                "java.enum:com.acme.E:implements:java.interface:com.acme.Iface");
        assertThat(ofType(run.links(), "extends")).isEmpty();
        // No implicit-Enum supertype diagnostic.
        assertThat(run.context().diagnostics()).isEmpty();
    }

    @Test
    void recordImplementsInterfaceMintsImplements() throws IOException {
        write("src/main/java/com/acme/Iface.java", "package com.acme;\npublic interface Iface {}\n");
        write("src/main/java/com/acme/R.java",
                "package com.acme;\npublic record R(int x) implements Iface {}\n");

        assertThat(ofType(run().links(), "implements")).extracting(Link::id).containsExactly(
                "java.record:com.acme.R:implements:java.interface:com.acme.Iface");
    }

    @Test
    void nestedClassExtendsAndImplementsExactIds() throws IOException {
        write("src/main/java/com/acme/Base.java", "package com.acme;\npublic class Base {}\n");
        write("src/main/java/com/acme/Iface.java", "package com.acme;\npublic interface Iface {}\n");
        write("src/main/java/com/acme/Outer.java",
                "package com.acme;\npublic class Outer {\n"
                        + "    public static class Inner extends Base implements Iface {}\n}\n");

        List<Link> links = run().links();
        assertThat(links).extracting(Link::id).containsExactlyInAnyOrder(
                "java.class:com.acme.Outer.Inner:extends:java.class:com.acme.Base",
                "java.class:com.acme.Outer.Inner:implements:java.interface:com.acme.Iface");
    }

    @Test
    void idempotentReExtractionYieldsIdenticalEdgeSet() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic interface A {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B implements A {}\n");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);

        java.util.function.Function<List<Artifact>, List<String>> ids = a -> {
            LinkContext ctx = new LinkContext(
                    new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                    query -> null, a, LinkExtractionScope.PROJECT_WIDE);
            return new JavaInheritanceLinkExtractor().extract(ctx).stream().map(Link::id).sorted().toList();
        };
        assertThat(ids.apply(artifacts)).isEqualTo(ids.apply(artifacts));
        assertThat(ids.apply(artifacts)).containsExactly(
                "java.class:com.acme.B:implements:java.interface:com.acme.A");
    }

    @Test
    void localOverrideAnnotationWithNoMatchingSuperYieldsDiagnostic() throws IOException {
        // FR-018(i): @Override on a method with no matching super signature → zero edges + diagnostic.
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    @Override public void z() {}\n}\n");

        Run run = run();
        assertThat(ofType(run.links(), "overrides")).isEmpty();
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.OVERRIDE_TARGET_UNRESOLVED)).hasSize(1);
    }

    @Test
    void malformedKindImplementsResolvingToClassYieldsNoEdge() throws IOException {
        // `implements Thing` where Thing resolves to a CLASS artifact (not an interface) → malformed →
        // no implements edge + diagnostic (the clause kind must match the resolved target kind).
        write("src/main/java/com/acme/Thing.java", "package com.acme;\npublic class Thing {}\n");
        write("src/main/java/com/acme/Bad.java", "package com.acme;\npublic class Bad implements Thing {}\n");

        Run run = run();
        assertThat(ofType(run.links(), "implements")).isEmpty();
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED)).hasSize(1);
    }

    @Test
    void cyclicSupertypeChainTerminatesAndMintsOnlyDirectEdges() throws IOException {
        // Pathological mutually-referencing types: A extends B, B extends A. JavaParser parses both; the
        // ancestry walk must terminate (cycle guard) and mint only the two direct extends edges.
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A extends B {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B extends A {}\n");

        List<Link> e = ofType(run().links(), "extends");
        assertThat(e).extracting(Link::id).containsExactlyInAnyOrder(
                "java.class:com.acme.A:extends:java.class:com.acme.B",
                "java.class:com.acme.B:extends:java.class:com.acme.A");
    }

    @Test
    void anonymousClassOriginatesNoInheritanceEdges() throws IOException {
        // Anonymous classes are not materialized as java.class artifacts → zero anonymous-originated edges.
        write("src/main/java/com/acme/Iface.java",
                "package com.acme;\npublic interface Iface {\n    void m();\n}\n");
        write("src/main/java/com/acme/Host.java",
                "package com.acme;\npublic class Host {\n"
                        + "    Iface make() { return new Iface() { public void m() {} }; }\n}\n");

        List<Link> links = run().links();
        // No edge whose source is an anonymous type; the only inheritance edge in this fixture would be from
        // an anonymous class, so there are zero inheritance edges.
        assertThat(ofType(links, "implements")).isEmpty();
        assertThat(ofType(links, "overrides")).isEmpty();
    }

    @Test
    void genericInterfaceErasureTargetsErasedInterface() throws IOException {
        // class C implements Iface<String> → the implements edge targets the ERASED Iface.
        write("src/main/java/com/acme/Iface.java", "package com.acme;\npublic interface Iface<T> {}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C implements Iface<String> {}\n");

        assertThat(ofType(run().links(), "implements")).extracting(Link::id).containsExactly(
                "java.class:com.acme.C:implements:java.interface:com.acme.Iface");
    }

    @Test
    void malformedKindExtendsResolvingToInterfaceYieldsNoEdge() throws IOException {
        // `class Bad extends Thing` where Thing resolves to an INTERFACE artifact (not a class) → malformed →
        // no extends edge + diagnostic (the resolved target kind must match the clause).
        write("src/main/java/com/acme/Thing.java", "package com.acme;\npublic interface Thing {}\n");
        write("src/main/java/com/acme/Bad.java", "package com.acme;\npublic class Bad extends Thing {}\n");

        Run run = run();
        assertThat(ofType(run.links(), "extends")).isEmpty();
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED)).hasSize(1);
    }

    @Test
    void samePackagePackagePrivateBothSidesOverridesAndMintsTypeEdge() throws IOException {
        // A package-private super method is visible+overridable to a same-package subtype with a package-
        // private override → exactly one overrides edge (the same-package control for FR-005(f)).
        write("src/main/java/p/A.java", "package p;\npublic class A {\n    void k(String s) {}\n}\n");
        write("src/main/java/p/B.java", "package p;\npublic class B extends A {\n    void k(String s) {}\n}\n");

        List<Link> links = run().links();
        assertThat(ofType(links, "overrides")).extracting(Link::id).containsExactly(
                "java.method:p.B#k(String):overrides:java.method:p.A#k(String)");
        assertThat(ofType(links, "extends")).extracting(Link::id).containsExactly(
                "java.class:p.B:extends:java.class:p.A");
    }

    @Test
    void manyUnresolvedSupertypesAreDiagnosticBudgetSampled() throws IOException {
        // More than the per-code sample limit (10) of distinct unresolved external supertypes: the honest
        // diagnostic stream is SAMPLED (not flooded) — exactly the sample limit of concrete diagnostics
        // reach the sink. (Principle VI diagnostic sampling; emitBudgeted with budgetDiagnostics(code,10).)
        for (int i = 0; i < 15; i++) {
            write("src/main/java/com/acme/X" + i + ".java",
                    "package com.acme;\npublic class X" + i + " extends ExternalBase" + i + " {}\n");
        }
        Run run = run();
        assertThat(ofType(run.links(), "extends")).isEmpty();
        // Exactly the sample limit (10) of concrete supertype-unresolved diagnostics are emitted; the
        // remaining 5 are folded into the budget summary rather than flooding the sink.
        assertThat(diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED)).hasSize(10);
    }

    @Test
    void crossPackageProtectedSuperMethodIsOverridden() throws IOException {
        // protected is visible to subtypes ACROSS packages (unlike package-private) → override mints.
        write("src/main/java/p1/A.java", "package p1;\npublic class A {\n    protected void k() {}\n}\n");
        write("src/main/java/p2/B.java",
                "package p2;\npublic class B extends p1.A {\n    @Override protected void k() {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).extracting(Link::id).containsExactly(
                "java.method:p2.B#k():overrides:java.method:p1.A#k()");
    }

    @Test
    void nearestOfTwoDeclaringAncestorsWins() throws IOException {
        // C extends B extends A, ALL THREE declare m(); C's override target is the NEAREST (B), not A.
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void m() {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    public void m() {}\n}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C extends B {\n    public void m() {}\n}\n");

        List<Link> o = ofType(run().links(), "overrides");
        // B#m()→A#m() AND C#m()→B#m(); C must target B (nearest), never A.
        assertThat(o).extracting(Link::id).containsExactlyInAnyOrder(
                "java.method:com.acme.B#m():overrides:java.method:com.acme.A#m()",
                "java.method:com.acme.C#m():overrides:java.method:com.acme.B#m()");
    }

    @Test
    void interfaceStaticMethodIsNotOverridden() throws IOException {
        // An interface static method is not inherited and not overridable; a same-signature class method on
        // an implementor does NOT override it.
        write("src/main/java/com/acme/Iface.java",
                "package com.acme;\npublic interface Iface {\n    static void s() {}\n}\n");
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl implements Iface {\n    public static void s() {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).isEmpty();
    }

    @Test
    void overrideTargetUnresolvedDiagnosticCarriesActionableDetails() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    @Override public void z() {}\n}\n");

        Run run = run();
        List<Diagnostic> d = diags(run.context(), JavaInheritanceLinkExtractor.OVERRIDE_TARGET_UNRESOLVED);
        assertThat(d).hasSize(1);
        assertThat(d.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
        // candidateSupertypes names B's WRITTEN supertypes (here: A) — the actionable "where the overridden
        // method should live" — not the subtype itself (RC-006 why-not actionability).
        assertThat(d.get(0).details())
                .containsEntry("method", "java.method:com.acme.B#z()")
                .containsEntry("declaringArtifact", "java.class:com.acme.B")
                .containsEntry("candidateSupertypes", List.of("A"));
        assertThat(d.get(0).affectedArtifactIds()).containsExactly("java.method:com.acme.B#z()");
    }

    @Test
    void syntheticMethodArtifactNeverBecomesOverrideSourceOrTarget() throws IOException {
        // FR-005a: a synthesized method artifact carrying a `synthetic`/`bridge` modifier is excluded from
        // the override table entirely (never an overrides source OR target). Source-AST parsing does not emit
        // these, so we synthesize the artifacts directly to pin the guarantee. Base#m() is a normal method;
        // Bridge#m() is flagged `bridge` → no overrides edge from OR to it (only the extends type edge mints).
        Artifact baseType = new Artifact("java.class:com.x.Base", "java.class", "module", "Base", "com.x.Base",
                "Java class com.x.Base", "com.x.Base", "src/main/java/com/x/Base.java",
                Map.of(JavaArtifactFields.PACKAGE_NAME, "com.x"), "java-source", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source",
                        "src/main/java/com/x/Base.java", 1, 1, "", "t",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
        Artifact baseM = method("java.method:com.x.Base#m()", "com.x.Base", "com.x",
                "public", List.of(), List.of(), "src/main/java/com/x/Base.java");
        Artifact bridgeType = new Artifact("java.class:com.x.Bridge", "java.class", "module", "Bridge",
                "com.x.Bridge", "Java class com.x.Bridge", "com.x.Bridge", "src/main/java/com/x/Bridge.java",
                Map.of(JavaArtifactFields.PACKAGE_NAME, "com.x", JavaArtifactFields.SUPERCLASS, "Base"),
                "java-source", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source",
                        "src/main/java/com/x/Bridge.java", 1, 1, "", "t",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
        // Bridge#m() flagged `bridge` → excluded from the override table.
        Artifact bridgeM = method("java.method:com.x.Bridge#m()", "com.x.Bridge", "com.x",
                "public", List.of("bridge"), List.of("Override"), "src/main/java/com/x/Bridge.java");

        LinkContext ctx = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, List.of(baseType, baseM, bridgeType, bridgeM), null);
        List<Link> links = new JavaInheritanceLinkExtractor().extract(ctx);
        assertThat(ofType(links, "overrides")).isEmpty();
        assertThat(ofType(links, "extends")).extracting(Link::id).containsExactly(
                "java.class:com.x.Bridge:extends:java.class:com.x.Base");
    }

    private static Artifact method(String id, String containingFqn, String pkg, String visibility,
            List<String> modifiers, List<String> annotations, String sourcePath) {
        String qn = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "module", "m", qn, "Java method " + qn, qn, sourcePath,
                Map.of(JavaArtifactFields.CONTAINING_TYPE, containingFqn,
                        JavaArtifactFields.PACKAGE_NAME, pkg,
                        JavaArtifactFields.VISIBILITY, visibility,
                        JavaArtifactFields.MODIFIERS, modifiers,
                        JavaArtifactFields.ANNOTATIONS, annotations,
                        JavaArtifactFields.PARAMETER_TYPES, List.of()),
                "java-source", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source", sourcePath, 2, 2, "",
                        "t", io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }

    @Test
    void overrideResolvesThroughSuperclassesImplementedInterface() throws IOException {
        // C extends B; B implements I; I declares m(); B does NOT declare m(); C overrides m() →
        // C#m() → I#m() (the walk reaches the superclass's implemented interface).
        write("src/main/java/com/acme/I.java", "package com.acme;\npublic interface I {\n    void m();\n}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B implements I {}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C extends B {\n    public void m() {}\n}\n");

        // B is abstract-by-omission in source terms but JavaParser still extracts it; the only overrides edge
        // is C#m() → I#m() (B declares no m()).
        assertThat(ofType(run().links(), "overrides")).extracting(Link::id).containsExactly(
                "java.method:com.acme.C#m():overrides:java.method:com.acme.I#m()");
    }

    @Test
    void diamondInterfaceReachedByTwoPathsYieldsExactlyOneOverrideEdge() throws IOException {
        // C implements I1, I2; both I1 and I2 extend Base; Base declares m(); C overrides m(). Base is
        // reachable by two ancestry paths, but exactly ONE overrides edge is minted (no duplicate), and the
        // nearest match (Base) is the target.
        write("src/main/java/com/acme/Base.java",
                "package com.acme;\npublic interface Base {\n    void m();\n}\n");
        write("src/main/java/com/acme/I1.java", "package com.acme;\npublic interface I1 extends Base {}\n");
        write("src/main/java/com/acme/I2.java", "package com.acme;\npublic interface I2 extends Base {}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C implements I1, I2 {\n    public void m() {}\n}\n");

        assertThat(ofType(run().links(), "overrides")).extracting(Link::id).containsExactly(
                "java.method:com.acme.C#m():overrides:java.method:com.acme.Base#m()");
    }

    @Test
    void annotationDeclarationOriginatesNoInheritanceEdges() throws IOException {
        // An @interface (annotation type) cannot extend/implement in source → zero inheritance edges and no
        // diagnostic (it has no written extends/implements clause).
        write("src/main/java/com/acme/Marker.java",
                "package com.acme;\npublic @interface Marker {\n    String value() default \"\";\n}\n");

        Run run = run();
        assertThat(run.links()).isEmpty();
        assertThat(run.context().diagnostics()).isEmpty();
    }

    @Test
    void interfaceExtendingUnresolvableInterfaceTakesHonestyPath() throws IOException {
        // The interface side of the honesty path: `interface Sub extends ExternalIface` (no project artifact)
        // → zero edges + one supertype-unresolved diagnostic of type `extends`.
        write("src/main/java/com/acme/Sub.java",
                "package com.acme;\npublic interface Sub extends ExternalIface {}\n");

        Run run = run();
        assertThat(ofType(run.links(), "extends")).isEmpty();
        List<Diagnostic> d = diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED);
        assertThat(d).hasSize(1);
        assertThat(d.get(0).details()).containsEntry("type", "extends")
                .containsEntry("unresolvedName", "ExternalIface")
                .containsEntry("declaringArtifact", "java.interface:com.acme.Sub");
    }

    @Test
    void mixedResolvableSupertypeAndUnresolvableInterfaceMintsOnlyResolvableEdgePlusDiagnostic()
            throws IOException {
        // class C extends A (resolvable, project) implements ExternalIface (unresolvable): exactly one
        // extends edge AND one implements diagnostic — partial honesty, no fabrication of the missing edge.
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C extends A implements ExternalIface {}\n");

        Run run = run();
        assertThat(ofType(run.links(), "extends")).extracting(Link::id).containsExactly(
                "java.class:com.acme.C:extends:java.class:com.acme.A");
        assertThat(ofType(run.links(), "implements")).isEmpty();
        List<Diagnostic> d = diags(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED);
        assertThat(d).hasSize(1);
        assertThat(d.get(0).details()).containsEntry("type", "implements");
    }

    @Test
    void everySourceDerivedEdgeCarriesProvenanceAndNonEmptyEvidence() throws IOException {
        // Cross-cutting invariant: every minted edge has provenance=source-derived AND non-empty evidence
        // with producer java-source and a 1-based line (Principle III evidence discipline).
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {\n    public void m() {}\n}\n");
        write("src/main/java/com/acme/I.java", "package com.acme;\npublic interface I {}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A implements I {\n    @Override public void m() {}\n}\n");

        List<Link> links = run().links();
        assertThat(links).hasSize(3);
        assertThat(links).allSatisfy(l -> {
            assertThat(l.fields()).containsEntry("provenance", "source-derived");
            assertThat(l.evidence()).hasSize(1);
            assertThat(l.evidence().get(0).producer()).isEqualTo("java-source");
            assertThat(l.evidence().get(0).lineStart()).isGreaterThanOrEqualTo(1);
        });
    }

    @Test
    void realisticClassWithSuperInterfacesAndOverridesMintsExactFullEdgeSet() throws IOException {
        // Integration: one class that extends a class, implements two interfaces, and overrides methods from
        // both the superclass and an interface → assert the COMPLETE edge set by full id (no extras).
        write("src/main/java/com/acme/Base.java",
                "package com.acme;\npublic class Base {\n    public void save() {}\n}\n");
        write("src/main/java/com/acme/Named.java",
                "package com.acme;\npublic interface Named {\n    String name();\n}\n");
        write("src/main/java/com/acme/Audited.java", "package com.acme;\npublic interface Audited {}\n");
        write("src/main/java/com/acme/Service.java",
                "package com.acme;\npublic class Service extends Base implements Named, Audited {\n"
                        + "    @Override public void save() {}\n"
                        + "    @Override public String name() { return \"s\"; }\n}\n");

        List<Link> links = run().links();
        assertThat(links).extracting(Link::id).containsExactlyInAnyOrder(
                "java.class:com.acme.Service:extends:java.class:com.acme.Base",
                "java.class:com.acme.Service:implements:java.interface:com.acme.Named",
                "java.class:com.acme.Service:implements:java.interface:com.acme.Audited",
                "java.method:com.acme.Service#save():overrides:java.method:com.acme.Base#save()",
                "java.method:com.acme.Service#name():overrides:java.method:com.acme.Named#name()");
    }
}
