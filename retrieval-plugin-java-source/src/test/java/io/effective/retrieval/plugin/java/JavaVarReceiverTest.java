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
 * CG5 (Feature 277) — US2: a {@code var} local types from its initializer (reusing the 210 chain machinery
 * + the D5/D6 branches), bounded by {@code MAX_CHAIN_DEPTH}; unresolvable initializers stay untyped →
 * honest path. Each positive row pairs with the explicit-typed equivalent (GREEN-both positive control)
 * isolating the var path; negatives assert edge-absent + diagnostic-present.
 */
class JavaVarReceiverTest {
    @TempDir
    Path project;

    private LinkContext context;

    private List<Link> run() {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        this.context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        return new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    private List<Diagnostic> receiverUnresolved() {
        return context.diagnostics().stream()
                .filter(d -> d.code().equals(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                .toList();
    }

    private void foo() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Foo.java", """
                package a;
                public class Foo { public void run() {} public void m() {} }
                """);
    }

    @Test
    void varFromMethodCallInitializerResolves() throws IOException {
        // AC2 — var x = make(); (Foo make() project-local) + x.run() → exact edge. Positive control:
        // the same x.run() via an explicit `Foo x = make();` types identically (GREEN both).
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    Foo make() { return new Foo(); }
                    void varForm() { var x = make(); x.run(); }
                    void typedForm() { Foo x = make(); x.run(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#varForm()", "java.method:a.Foo#run()")).isNotNull();
        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#typedForm()", "java.method:a.Foo#run()")).isNotNull();
        assertThat(receiverUnresolved())
                .noneSatisfy(d -> assertThat(d.details()).containsEntry("call", "run()"));
    }

    @Test
    void varFromNewInitializerResolves() throws IOException {
        // AC2-new — var x = new Foo(); + x.run() → exact edge.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c() { var x = new Foo(); x.run(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c()", "java.method:a.Foo#run()")).isNotNull();
    }

    @Test
    void varFromCastInitializerComposes() throws IOException {
        // AC2-compose — var x = (Foo) o; + x.m() → exact edge (routes through the D5 cast branch).
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c(Object o) { var x = (Foo) o; x.m(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c(Object)", "java.method:a.Foo#m()")).isNotNull();
    }

    @Test
    void varFromFieldAccessInitializerResolves() throws IOException {
        // AC2-fieldinit — var x = this.foo; (foo:Foo) + x.run() → exact edge (D6 field-access init).
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    private Foo foo;
                    void c() { var x = this.foo; x.run(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c()", "java.method:a.Foo#run()")).isNotNull();
    }

    @Test
    void varFromChainedFieldAccessInitializerResolves() throws IOException {
        // AC2-chainfield — var x = make().foo; (Foo make(), Foo.foo:Bar) + x.run() → exact Bar#run().
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Bar.java", """
                package a;
                public class Bar { public void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Foo.java", """
                package a;
                public class Foo { public Bar foo; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    Foo make() { return new Foo(); }
                    void c() { var x = make().foo; x.run(); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Caller#c()", "java.method:a.Bar#run()")).isNotNull();
    }

    @Test
    void varFromUnresolvableInitializerTakesHonestPath() throws IOException {
        // AC2-honest (NEG) — var x = unresolvable(); + x.run() → no edge + call_receiver_unresolved.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c() { var x = unresolvable(); x.run(); }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .doesNotContain(org.assertj.core.api.Assertions.tuple(
                        "java.method:a.Caller#c()", "java.method:a.Foo#run()"));
        assertThat(receiverUnresolved())
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "run()"));
    }

    @Test
    void varFromChainBeyondMaxDepthTakesHonestPath() throws IOException {
        // AC2-bound (NEG) — a var chain exceeding MAX_CHAIN_DEPTH stays untyped → honest path.
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Chain.java", """
                package a;
                public class Chain {
                    Chain a() { return this; }
                    Chain b() { return this; }
                    Chain c() { return this; }
                    Chain d() { return this; }
                    Chain e() { return this; }
                    public void run() {}
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    private Chain chain;
                    void c() { var x = chain.a().b().c().d().e(); x.run(); }
                }
                """);

        List<Link> links = run();

        // The 5-hop initializer chain exceeds the depth bound at the deepest hop → var x stays untyped →
        // x.run() takes the honest path (no Chain#run edge from c()) + the exact receiver-unresolved code.
        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .doesNotContain(org.assertj.core.api.Assertions.tuple(
                        "java.method:a.Caller#c()", "java.method:a.Chain#run()"));
        assertThat(receiverUnresolved())
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "run()"));
    }

    @Test
    void varFromFieldInitializerWithUnresolvedFieldTypeTakesHonestPath() throws IOException {
        // AC2-fieldinit-honest (NEG) — var x = this.foo; where foo's type does not resolve uniquely →
        // untyped → honest path.
        foo();
        JavaCallLinkTestFixtures.write(project, "src/main/java/x/Amb.java", """
                package x;
                public class Amb { public void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/y/Amb.java", """
                package y;
                public class Amb { public void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    private Amb foo;
                    void c() { var x = this.foo; x.run(); }
                }
                """);

        List<Link> links = run();

        // Amb is an ambiguous simple name (x.Amb / y.Amb, no import) → field type unresolved → var untyped.
        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:x.Amb#run()", "java.method:y.Amb#run()");
        assertThat(receiverUnresolved())
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "run()"));
    }

    @Test
    void varFromLiteralInitializerTakesHonestPath() throws IOException {
        // AC2-literal (NEG) — var x = 1; + x.toString() → non-typing form → untyped → honest path.
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c() { var x = 1; x.toString(); }
                }
                """);

        List<Link> links = run();

        // A primitive literal types nothing project-local → no fabricated edge + the honest receiver-
        // unresolved code (the var stays untyped, so x.toString() resolves no project-local receiver).
        assertThat(links).extracting(Link::sourceId).doesNotContain("java.method:a.Caller#c()");
        assertThat(receiverUnresolved())
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "toString()"));
    }
}
