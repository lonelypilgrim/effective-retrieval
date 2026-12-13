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
 * Feature 210 — AC2 (FR-009/FR-009a/SC-002). A dedicated, hand-enumerated corpus fixture with N=3
 * now-resolvable method-chain sites and M=2 genuinely-unresolvable sites. AC2 is a POST-state
 * MEASUREMENT (I2): we assert (a) the EXACT post {@code java.call_receiver_unresolved} count == M over
 * the fixture's project-local sites, and (b) a {@code containsExactly} resolved target-id set proving
 * the N sites each produced the expected edge + strategy + confidence. Together they pin the delta
 * N=3 by measurement. The pre-feature count (M+N = 5) is documented here as a design comment only —
 * NOT a runtime assertion (a post-feature test cannot observe the pre-feature integer).
 *
 * <p>Pre-feature, by construction: all 5 chained sites emitted {@code java.call_receiver_unresolved}
 * (the MethodCallExpr-scope receiver was untypable). Post-feature: the N=3 resolvable ones lose that
 * diagnostic and gain an edge; the M=2 genuinely-unresolvable ones still emit it.
 *
 * <p>Site enumeration (each classification is unambiguous BY DESIGN, FR-009a):
 * <ul>
 *   <li>N1 (RESOLVABLE, method-chain-receiver/HEURISTIC): {@code holder.alpha().run()} — alpha()
 *       uniquely returns project-local Alpha, which declares run().</li>
 *   <li>N2 (RESOLVABLE, method-chain-receiver/HEURISTIC): {@code holder.service().run()} —
 *       service() uniquely returns interface Service; CG2 (Feature 274) retired the single-implementor
 *       redirect, so the outer run() attaches to the INTERFACE method Service#run() (static target /
 *       unique member on the derived interface receiver) via the method-chain-receiver path.</li>
 *   <li>N3 (RESOLVABLE, method-chain-receiver/HEURISTIC): {@code holder.beta().tag()} — beta()
 *       uniquely returns project-local Beta, which declares tag().</li>
 *   <li>M1 (UNRESOLVABLE): {@code makeObject().toString()} — makeObject() returns external-qualified
 *       java.lang.Object (non-project-local) -> no edge, receiver-unresolved.</li>
 *   <li>M2 (UNRESOLVABLE): {@code makeList().size()} — makeList() returns external java.util.List
 *       (non-project-local) -> no edge, receiver-unresolved.</li>
 * </ul>
 */
class JavaCallReceiverUnresolvedCountTest {
    @TempDir
    Path project;

    private static final int N_RESOLVABLE = 3;
    private static final int M_UNRESOLVABLE = 2;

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

    private void writeFixture() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Alpha.java", """
                package com.ac;
                public class Alpha { void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Beta.java", """
                package com.ac;
                public class Beta { void tag() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Service.java", """
                package com.ac;
                public interface Service { void run(); }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/OnlyService.java", """
                package com.ac;
                public class OnlyService implements Service { public void run() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Holder.java", """
                package com.ac;
                public class Holder {
                    Alpha alpha() { return new Alpha(); }
                    Beta beta() { return new Beta(); }
                    Service service() { return new OnlyService(); }
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/com/ac/Sites.java", """
                package com.ac;
                import java.util.List;
                import java.util.ArrayList;
                public class Sites {
                    private Holder holder;
                    // N1 resolvable -> method-chain-receiver
                    public void n1() { holder.alpha().run(); }
                    // N2 resolvable -> single-implementor-interface
                    public void n2() { holder.service().run(); }
                    // N3 resolvable -> method-chain-receiver
                    public void n3() { holder.beta().tag(); }
                    // M1 unresolvable -> inner returns external-qualified Object
                    public void m1() { makeObject().toString(); }
                    // M2 unresolvable -> inner returns external java.util.List
                    public void m2() { makeList().size(); }
                    Object makeObject() { return new Object(); }
                    List<String> makeList() { return new ArrayList<>(); }
                }
                """);
    }

    @Test
    void postFeatureUnresolvedCountIsExactlyMAndResolvableSitesProduceExpectedEdges() throws IOException {
        // Pre-feature (design comment only, NOT asserted): all M+N = 5 chained sites emitted
        // java.call_receiver_unresolved. Post-feature we MEASURE the post state below.
        assertThat(M_UNRESOLVABLE + N_RESOLVABLE).isEqualTo(5);

        writeFixture();

        List<Link> links = run();

        // (a) EXACT post-state: only the M genuinely-unresolvable sites remain unresolved.
        assertThat(receiverUnresolved())
                .as("post-feature receiver-unresolved count == M")
                .hasSize(M_UNRESOLVABLE);
        assertThat(receiverUnresolved()).extracting(d -> d.details().get("call"))
                .containsExactlyInAnyOrder("toString()", "size()");

        // (b) the N now-resolvable sites each produced exactly the expected edge + strategy + confidence.
        Link n1 = JavaCallLinkTestFixtures.link(links,
                "java.method:com.ac.Sites#n1()", "java.method:com.ac.Alpha#run()");
        assertThat(n1.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(n1.fields()).containsEntry("resolutionStrategy", "method-chain-receiver");

        // CG2: N2 now attaches to the INTERFACE method (redirect retired), HEURISTIC, method-chain-receiver.
        Link n2 = JavaCallLinkTestFixtures.link(links,
                "java.method:com.ac.Sites#n2()", "java.method:com.ac.Service#run()");
        assertThat(n2.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(n2.fields()).containsEntry("resolutionStrategy", "method-chain-receiver");

        Link n3 = JavaCallLinkTestFixtures.link(links,
                "java.method:com.ac.Sites#n3()", "java.method:com.ac.Beta#tag()");
        assertThat(n3.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(n3.fields()).containsEntry("resolutionStrategy", "method-chain-receiver");

        // The exact set of outer-chained resolved targets for the N sites (pins the delta N=3).
        assertThat(List.of(n1.targetId(), n2.targetId(), n3.targetId()))
                .containsExactlyInAnyOrder(
                        "java.method:com.ac.Alpha#run()",
                        "java.method:com.ac.Service#run()",
                        "java.method:com.ac.Beta#tag()");
    }
}
