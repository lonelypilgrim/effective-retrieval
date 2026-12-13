package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 210 — US3 (AC3, FR-004/FR-005). Genuinely-unresolvable chained receivers MUST NOT fabricate
 * an edge; they fall back to the existing uncertainty diagnostic unchanged. Also a determinism guard
 * (FR-007/SC-005) over a shuffled artifact/source order.
 */
class JavaChainedReceiverNoFabricationTest {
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
    void innerCallReturningExternalObjectYieldsNoEdgeAndOneReceiverUnresolved() throws IOException {
        // (a) inner returns external-qualified java.lang.Object -> not project-local -> no edge.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    public void call() { produce().consume(); }
                    Object produce() { return null; }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:com.acme.Caller#consume()");
        assertThat(receiverUnresolved()).singleElement().satisfies(d -> {
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("java-source");
            assertThat(d.details()).containsEntry("classification", "project-local");
            assertThat(d.details()).containsEntry("call", "consume()");
            assertThat(d.details()).containsEntry("receiver", "produce()");
        });
    }

    @Test
    void innerCallAmbiguousSameArityYieldsNoEdgeAndReceiverUnresolved() throws IOException {
        // (b) the inner call pick(x) has TWO same-arity project-local overloads -> arity filter leaves
        // 2 candidates -> not unique -> no edge. Proves the I5 arity filter does NOT collapse a genuine
        // same-arity overload-ambiguity into a false single match.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Widget.java", """
                package com.acme;
                public class Widget { void use() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Factory.java", """
                package com.acme;
                public class Factory {
                    Widget pick(String s) { return new Widget(); }
                    Widget pick(Integer i) { return new Widget(); }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Factory factory;
                    public void call() { factory.pick(anything()).use(); }
                    Object anything() { return null; }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:com.acme.Widget#use()");
        assertThat(receiverUnresolved()).extracting(d -> d.details().get("call"))
                .contains("use()");
    }

    @Test
    void externalTypedInnerReceiverProducesNoProjectLocalEdge() throws IOException {
        // (c) the inner call's receiver is an imported external type (java.util.List static factory);
        // the chained outer toString() cannot type to a project-local edge.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                import java.util.List;
                public class Caller {
                    public void call(String id) { List.of(id).toString(); }
                }
                """);

        List<Link> links = run();

        assertThat(links).isEmpty();
        // toString() on the chained result -> project-local receiver-unresolved (List.of -> external).
        assertThat(receiverUnresolved()).extracting(d -> d.details().get("call"))
                .contains("toString()");
    }

    @Test
    void multiImplInterfaceThroughChainDoesNotRedirectToAnyImpl() throws IOException {
        // (d) O1: the derived receiver type is a MULTI-impl interface -> the single-impl redirect must
        // NOT fire. No edge to either implementor (the guard holds on the chain path specifically). The
        // outer call resolves only to the interface's OWN declared method (no fabricated impl edge).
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
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder { Service service() { return new AlphaService(); } }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/acme/Caller.java", """
                package com.acme;
                public class Caller {
                    private Holder holder;
                    public void call() { holder.service().run(); }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:com.acme.AlphaService#run()",
                        "java.method:com.acme.BetaService#run()")
                .contains("java.method:com.acme.Service#run()");
    }

    @Test
    void chainedResolutionIsDeterministicAcrossShuffledArtifactOrder() throws IOException {
        // FR-007/SC-005: shuffle the artifact list across permutations and assert byte-identical link
        // and receiver-unresolved diagnostic sets. Mixes resolvable + unresolvable chained sites.
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Alpha.java", """
                package com.ac;
                public class Alpha { void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Holder.java", """
                package com.ac;
                public class Holder {
                    Alpha alpha() { return new Alpha(); }
                    Object opaque() { return null; }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Sites.java", """
                package com.ac;
                public class Sites {
                    private Holder holder;
                    public void resolvable() { holder.alpha().run(); }
                    public void unresolvable() { holder.opaque().toString(); }
                }
                """);

        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        List<io.effective.retrieval.core.api.model.Artifact> artifacts =
                new ArrayList<>(JavaCallLinkTestFixtures.artifacts(project, profile).artifacts());

        String reference = null;
        String referenceDiags = null;
        for (int permutation = 0; permutation < 4; permutation++) {
            Collections.shuffle(artifacts, new java.util.Random(permutation));
            LinkContext ctx = JavaCallLinkTestFixtures.linkContext(profile, List.copyOf(artifacts));
            List<Link> links = new JavaCallLinkExtractor().extract(ctx);
            String signature = links.stream().map(Link::id).sorted().toList().toString();
            String diags = ctx.diagnostics().stream()
                    .filter(d -> d.code().equals(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                    .map(d -> d.code() + "|" + d.details()).sorted().toList().toString();
            if (reference == null) {
                reference = signature;
                referenceDiags = diags;
            } else {
                assertThat(signature).as("link set permutation " + permutation).isEqualTo(reference);
                assertThat(diags).as("diag set permutation " + permutation).isEqualTo(referenceDiags);
            }
        }
        // Sanity: the resolvable site produced its edge and the unresolvable one its diagnostic.
        assertThat(reference).contains("java.method:com.ac.Alpha#run()");
        assertThat(referenceDiags).contains("toString()");
    }
}
