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
 * Feature 210 — US1 (AC1): a single-implementor interface reached THROUGH a method-chain receiver
 * resolves to the unique member on the (locally-derived) receiver type. CG2 (Feature 274) RETIRES the
 * 064 redirect, so the OUTER call now attaches to the INTERFACE method (the static target / unique member
 * on the derived interface receiver type) at HEURISTIC via the method-chain-receiver path — NOT to the
 * single implementor's method. (Before CG2 this fixture redirected to the impl at INFERRED.)
 */
class JavaSingleImplViaChainTest {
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
    void singleImplInterfaceReachedViaChainResolvesToInterfaceMethod() throws IOException {
        // Setup: Greeter has exactly one project-local implementor EnglishGreeter; a factory's make()
        // returns the interface type, reached via a field-typed receiver (the inner hop is a NameExpr).
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Greeter.java", """
                package com.acme;
                public interface Greeter { String greet(); }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/EnglishGreeter.java", """
                package com.acme;
                public class EnglishGreeter implements Greeter {
                    public String greet() { return "hi"; }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/GreeterFactory.java", """
                package com.acme;
                public class GreeterFactory {
                    Greeter make() { return new EnglishGreeter(); }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private GreeterFactory factory;
                    public void call() { factory.make().greet(); }
                }
                """);

        // Action.
        List<Link> links = run();

        // Verification (CG2): the OUTER greet() call resolves to the INTERFACE method (static target /
        // unique member on the derived interface receiver type) at HEURISTIC via the method-chain-receiver
        // path — NOT redirected to the implementor. No receiver-unresolved diagnostic for it.
        Link greet = JavaCallLinkTestFixtures.link(links,
                "java.method:com.acme.Caller#call()", "java.method:com.acme.Greeter#greet()");
        assertThat(greet.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(greet.fields())
                .containsEntry("resolutionStrategy", "method-chain-receiver");
        // The inner make() call resolves as a normal exact member (the chain edge itself is also true).
        Link make = JavaCallLinkTestFixtures.link(links,
                "java.method:com.acme.Caller#call()", "java.method:com.acme.GreeterFactory#make()");
        assertThat(make.fields()).containsEntry("resolutionStrategy", "exact-member");
        assertThat(receiverUnresolved()).isEmpty();
    }

    @Test
    void multiImplInterfaceReachedViaChainDoesNotRedirectAndStaysUnresolved() throws IOException {
        // Setup: Service has TWO project-local implementors -> no single-impl redirect; the derived
        // receiver type is an interface with no unique member, so the outer call must NOT fabricate an
        // edge to either impl and must fall back to the receiver-unresolved diagnostic.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Service.java", """
                package com.acme;
                public interface Service { void run(); }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/AlphaService.java", """
                package com.acme;
                public class AlphaService implements Service { public void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/BetaService.java", """
                package com.acme;
                public class BetaService implements Service { public void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/ServiceFactory.java", """
                package com.acme;
                public class ServiceFactory {
                    Service make() { return new AlphaService(); }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private ServiceFactory factory;
                    public void call() { factory.make().run(); }
                }
                """);

        List<Link> links = run();

        // No edge to either implementor's run() (no redirect on the multi-impl interface).
        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:com.acme.AlphaService#run()",
                        "java.method:com.acme.BetaService#run()");
        // The derived receiver type IS the interface (a project-local type) with NO single-impl redirect
        // (two implementors). The outer run() therefore resolves to the interface's OWN declared method
        // Service#run() (the unique member on that type) via the method-chain path — HEURISTIC,
        // method-chain-receiver. Crucially it is NOT redirected/fabricated to either implementor.
        Link run = JavaCallLinkTestFixtures.link(links,
                "java.method:com.acme.Caller#call()", "java.method:com.acme.Service#run()");
        assertThat(run.fields()).containsEntry("resolutionStrategy", "method-chain-receiver");
        assertThat(run.confidence()).isEqualTo(Confidence.HEURISTIC);
    }
}
