package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Confidence;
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
 * Feature 210 — US2 (P2): a method-chain / fluent-builder receiver whose inner call resolves to a
 * unique project-local method with a project-local return type produces the OUTER edge at HEURISTIC
 * with the additive {@code method-chain-receiver} strategy. Also covers the MAX_CHAIN_DEPTH boundary
 * (truncation, not nuke) and single-impl precedence over the HEURISTIC chain label.
 */
class JavaChainedReceiverResolutionTest {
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

    @Test
    void builderChainResolvesOuterCallAtHeuristicWithMethodChainStrategy() throws IOException {
        // Setup: builder.build() returns project-local Widget, which declares use().
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Widget.java", """
                package com.acme;
                public class Widget { void use() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/WidgetBuilder.java", """
                package com.acme;
                public class WidgetBuilder { Widget build() { return new Widget(); } }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private WidgetBuilder builder;
                    public void call() { builder.build().use(); }
                }
                """);

        // Action.
        List<Link> links = run();

        // Verification: exactly one outer edge to Widget#use(), HEURISTIC, method-chain-receiver.
        Link use = JavaCallLinkTestFixtures.link(links,
                "java.method:com.acme.Caller#call()", "java.method:com.acme.Widget#use()");
        assertThat(use.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(use.fields())
                .containsEntry("resolutionStrategy", "method-chain-receiver")
                .containsEntry("targetPrecision", "method-chain-receiver")
                .containsEntry("candidateCount", 1)
                .containsEntry("candidateIds", List.of("java.method:com.acme.Widget#use()"));
        assertThat(links).extracting(Link::targetId).contains("java.method:com.acme.Widget#use()");
        assertThat(receiverUnresolved()).isEmpty();
    }

    @Test
    void staticFactoryChainResolvesOuterCallAtHeuristic() throws IOException {
        // The inner builder() is a STATIC project-local method on Widget reached via the type name.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Widget.java", """
                package com.acme;
                public class Widget {
                    void use() {}
                    static WidgetBuilder builder() { return new WidgetBuilder(); }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/WidgetBuilder.java", """
                package com.acme;
                public class WidgetBuilder { Widget build() { return new Widget(); } }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void call() { Widget.builder().build().use(); }
                }
                """);

        List<Link> links = run();

        Link use = JavaCallLinkTestFixtures.link(links,
                "java.method:com.acme.Caller#call()", "java.method:com.acme.Widget#use()");
        assertThat(use.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(use.fields()).containsEntry("resolutionStrategy", "method-chain-receiver");
        // The intermediate build() also resolves (its receiver Widget.builder() -> WidgetBuilder).
        assertThat(links).extracting(Link::targetId)
                .contains("java.method:com.acme.WidgetBuilder#build()",
                        "java.method:com.acme.Widget#use()");
        assertThat(receiverUnresolved()).isEmpty();
    }

    @Test
    void chainBeyondMaxDepthTruncatesButInBoundHopsStillResolve() throws IOException {
        // A self-returning chain a().b().c().d().e().f() on Chain. The innermost-typing hop for f()'s
        // receiver reaches depth == MAX_CHAIN_DEPTH (4) and is rejected, so f() yields NO edge + a
        // receiver-unresolved diagnostic. The shallower calls a()..e() are SEPARATE call sites whose own
        // receiver chains stay within the bound, so they STILL resolve (O2: truncate, do not nuke).
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Chain.java", """
                package com.acme;
                public class Chain {
                    Chain a() { return this; }
                    Chain b() { return this; }
                    Chain c() { return this; }
                    Chain d() { return this; }
                    Chain e() { return this; }
                    Chain f() { return this; }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Chain chain;
                    public void call() { chain.a().b().c().d().e().f(); }
                }
                """);

        List<Link> links = run();

        // a()..e() resolve (within-bound). f() does NOT.
        assertThat(links).extracting(Link::targetId)
                .contains("java.method:com.acme.Chain#a()",
                        "java.method:com.acme.Chain#b()",
                        "java.method:com.acme.Chain#c()",
                        "java.method:com.acme.Chain#d()",
                        "java.method:com.acme.Chain#e()")
                .doesNotContain("java.method:com.acme.Chain#f()");
        // f() is the out-of-bound call -> exactly one receiver-unresolved diagnostic for it.
        assertThat(receiverUnresolved()).singleElement().satisfies(d ->
                assertThat(d.details()).containsEntry("call", "f()"));
    }

    @Test
    void chainedReceiverTypeThatIsSingleImplInterfaceResolvesToInterfaceMethod() throws IOException {
        // CG2 (Feature 274): the single-implementor redirect is RETIRED. The derived receiver type is the
        // interface Greeter; the outer greet() now attaches to the INTERFACE method (static target / unique
        // member on the derived interface receiver) at HEURISTIC via the method-chain-receiver path — NOT
        // redirected to the impl at INFERRED.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Greeter.java", """
                package com.acme;
                public interface Greeter { String greet(); }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/EnglishGreeter.java", """
                package com.acme;
                public class EnglishGreeter implements Greeter { public String greet() { return "hi"; } }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder { Greeter greeter() { return new EnglishGreeter(); } }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Holder holder;
                    public void call() { holder.greeter().greet(); }
                }
                """);

        List<Link> links = run();

        Link greet = JavaCallLinkTestFixtures.link(links,
                "java.method:com.acme.Caller#call()", "java.method:com.acme.Greeter#greet()");
        assertThat(greet.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(greet.fields()).containsEntry("resolutionStrategy", "method-chain-receiver");
        assertThat(receiverUnresolved()).isEmpty();
    }
}
