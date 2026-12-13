package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG5 (Feature 277) — US3: cast ({@code ((Foo)o).m()}), parenthesized ({@code (foo).m()}), and
 * field-access ({@code this.x}/{@code Outer.this.x}/{@code expr.x}) receivers type under no-fabrication +
 * single-rule diagnostic-code selection (E4/E4a). Negative controls assert edge-absent + the EXACT
 * diagnostic code present. Every recovered-edge row is RED before its branch (T011/T012/T013).
 */
class JavaCastParenFieldReceiverTest {
    @TempDir
    Path project;

    private LinkContext context;

    private List<Link> run() {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        this.context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        return new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    private List<Diagnostic> diagnostics(String code) {
        return context.diagnostics().stream().filter(d -> d.code().equals(code)).toList();
    }

    private void foo() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Foo.java", """
                package a;
                public class Foo { public void m() {} }
                """);
    }

    @Test
    void castReceiverTypesViaCastTargetType() throws IOException {
        // AC3-cast — ((Foo) o).m() types via the cast target type Foo.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c(Object o) { ((Foo) o).m(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c(Object)", "java.method:a.Foo#m()")).isNotNull();
        assertThat(diagnostics(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED)).isEmpty();
    }

    @Test
    void parenthesizedReceiverRecursesToInner() throws IOException {
        // AC3-paren — (foo).m() where foo is a typed local of project-local Foo.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c() { Foo foo = new Foo(); (foo).m(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c()", "java.method:a.Foo#m()")).isNotNull();
    }

    @Test
    void thisFieldAccessReceiverTypes() throws IOException {
        // AC3-fieldaccess — this.foo.m() where foo is an own project-local-typed field.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    private Foo foo;
                    void c() { this.foo.m(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c()", "java.method:a.Foo#m()")).isNotNull();
    }

    @Test
    void thisFieldAccessReceiverTypesViaInheritedField() throws IOException {
        // AC3-fieldaccess variant — this.foo.m() where foo is an INHERITED field (own-fields-first then walk).
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { protected Foo foo; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller extends Base {
                    void c() { this.foo.m(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c()", "java.method:a.Foo#m()")).isNotNull();
    }

    @Test
    void qualifiedThisFieldAccessReceiverTypes() throws IOException {
        // AC3-qualified-this — Outer.this.foo.m() where foo is a field of the enclosing Outer type.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Outer.java", """
                package a;
                public class Outer {
                    private Foo foo;
                    class Inner {
                        void c() { Outer.this.foo.m(); }
                    }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Outer.Inner#c()", "java.method:a.Foo#m()")).isNotNull();
    }

    @Test
    void qualifiedThisQualifierIsDecidedByTheEnclosingPackage() throws IOException {
        // Feature 468 (FR-001, tier 3): inside a.Outer.Inner, `Outer` is a.Outer — the package decides it,
        // so the project homonym b.Outer is not in scope and Outer.this.foo types as a.Outer's Foo field.
        // Before 468 the union of every probe made this qualifier ambiguous and the call was dropped.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/b/Outer.java", """
                package b;
                public class Outer {}
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Outer.java", """
                package a;
                public class Outer {
                    private Foo foo;
                    class Inner {
                        void c() { Outer.this.foo.m(); }
                    }
                }
                """);

        assertThat(JavaCallLinkTestFixtures.link(run(),
                "java.method:a.Outer.Inner#c()", "java.method:a.Foo#m()")).isNotNull();
    }

    @Test
    void ambiguousQualifiedThisQualifierTakesHonestPathNoEnclosingFallback() throws IOException {
        // AC3-qualified-this (NEGATIVE, honesty invariant — receiver-recall.md:25) — Outer.this.foo.m()
        // where the `Outer` qualifier is AMBIGUOUS (two project-local `Outer` simple-name candidates,
        // a.Outer and b.Outer). The qualifier does NOT resolve to a UNIQUE project-local type, so the
        // field-access receiver MUST take the honest path: NO edge minted. The qualifier name is PRESENT
        // (Outer.this, not bare this), so the enclosing-type fallback MUST NOT fire — even though the
        // enclosing Inner type itself declares a project-local `foo` field that WOULD mint a wrong-target
        // a.Foo#m() edge if the fallback collapsed the absent-qualifier and non-unique-resolution cases.
        // Feature 468 (FR-001): the qualifier is ambiguous BY SCOPE — two on-demand imports supply `Twin` —
        // because a homonym in another package no longer makes a name that the package decides ambiguous
        // (see qualifiedThisQualifierIsDecidedByTheEnclosingPackage). Java would reject this file; the
        // heuristic extractor still sees it and must not guess.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Twin.java", """
                package a;
                public class Twin {}
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/b/Twin.java", """
                package b;
                public class Twin {}
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/c/Outer.java", """
                package c;
                import a.*;
                import b.*;
                public class Outer {
                    private Foo foo;
                    class Inner {
                        private Foo foo;
                        void c() { Twin.this.foo.m(); }
                    }
                }
                """);

        List<Link> links = run();

        // The ambiguous `Twin` qualifier yields ≥2 candidates → NO unique project-local type → NO edge.
        // (Without the fix, the enclosing-type fallback fires and mints the wrong-target a.Inner-field edge.)
        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .doesNotContain(org.assertj.core.api.Assertions.tuple(
                        "java.method:c.Outer.Inner#c()", "java.method:a.Foo#m()"));
        // Honest receiver-untypable diagnostic fires (the receiver type itself could not be resolved).
        assertThat(diagnostics(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "m()"));
    }

    @Test
    void exprDotFieldAccessReceiverTypes() throws IOException {
        // AC3-expr-x — bar.foo.m() where bar:Bar, Bar.foo:Foo (scope bar -> Bar -> field foo -> Foo).
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Bar.java", """
                package a;
                public class Bar { public Foo foo; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    private Bar bar;
                    void c() { bar.foo.m(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c()", "java.method:a.Foo#m()")).isNotNull();
    }

    @Test
    void externalCastEmitsExternalDependencyTarget() throws IOException {
        // AC3-external (NEGATIVE) — ((List) o).m() external cast type → external_dependency_target,
        // NOT call_receiver_unresolved. Uses the parenthesized shape to exercise the EnclosedExpr->CastExpr peel.
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                import java.util.List;
                public class Caller {
                    void c(Object o) { ((List) o).size(); }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::sourceId).doesNotContain("java.method:a.Caller#c(Object)");
        assertThat(diagnostics(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "size()"));
        assertThat(diagnostics(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                .noneSatisfy(d -> assertThat(d.details()).containsEntry("call", "size()"));
    }

    @Test
    void projectLocalCastUnresolvedTargetTakesHonestProjectLocalPath() throws IOException {
        // AC3-localunresolved (NEGATIVE) — ((Foo) o).nope() : the cast types to a project-local receiver Foo
        // but no nope() of that arity exists. The cast path is BYTE-IDENTICAL to the equivalent typed-local
        // `foo.nope()` shape (FR-011): the receiver is project-local-typed, so it takes the existing honest
        // project-local fallback path (`call_resolution_fallback`) — NOT the external diagnostic — and NO
        // fabricated `Foo#nope()` METHOD edge is minted (no-fabrication, FR-008). The binding AC contrast is
        // project-local-receiver-unresolved vs EXTERNAL: this asserts it is NOT external_dependency_target.
        // (Spec-vs-runtime reconciliation: a RESOLVED project-local receiver whose member is missing emits
        // `call_resolution_fallback`, the same honest project-local code the typed-receiver path emits, not
        // `call_receiver_unresolved` which fires only when the RECEIVER itself is untypable.)
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c(Object o) { ((Foo) o).nope(); }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::targetId).doesNotContain("java.method:a.Foo#nope()");
        assertThat(diagnostics(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .noneSatisfy(d -> assertThat(d.details()).containsEntry("call", "nope()"));
        assertThat(diagnostics(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "nope()"));
    }

    @Test
    void castToTypeVariableOrArrayTakesHonestPath() throws IOException {
        // AC3-casttypevar (NEGATIVE) — cast to a type variable / array type → no unique project-local type →
        // no edge, honest path (no fabricated edge).
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    <T> void g(T t) { ((T) t).m(); }
                    void h(Object o) { ((Foo[]) o).clone(); }
                }
                """);

        List<Link> links = run();

        // Neither cast resolves to a unique project-local class type → no Foo#m / Foo#clone project edge.
        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .doesNotContain(
                        org.assertj.core.api.Assertions.tuple("java.method:a.Caller#g(T)", "java.method:a.Foo#m()"));
        // The type-variable cast receiver `((T) t).m()` is untypable → the honest receiver-unresolved code
        // (NOT a fabricated edge). (The Foo[] array cast is a separate honest residual on the array receiver.)
        assertThat(diagnostics(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "m()"));
    }
}
