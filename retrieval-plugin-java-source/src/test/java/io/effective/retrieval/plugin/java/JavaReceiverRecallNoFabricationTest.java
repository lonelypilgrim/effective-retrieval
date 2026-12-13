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
import static org.assertj.core.api.Assertions.tuple;

/**
 * CG5 (Feature 277) — US4: the no-fabrication invariant + the diagnostic taxonomy pinned by a single mixed
 * fixture exercising all four miss-classes (some resolvable, some residual — incl. BOTH a project-local
 * residual AND an external residual). Asserts per diagnostic code by exact membership, NOT one aggregate
 * counter and NOT {@code size>0}.
 */
class JavaReceiverRecallNoFabricationTest {
    @TempDir
    Path project;

    private LinkContext context;

    private List<Link> run() {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        this.context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        return new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    private List<String> calls(String code) {
        return context.diagnostics().stream()
                .filter(d -> d.code().equals(code))
                .map(d -> String.valueOf(d.details().get("call")))
                .toList();
    }

    @Test
    void mixedFixtureResolvesResolvableSitesAndPreservesHonestResiduals() throws IOException {
        // Resolvable across the miss-classes: inherited-field (svc.save), var (x.run), cast (((Foo)o).m).
        // Residuals: a project-local-unresolved receiver (untypable bare name `mystery`) and an EXTERNAL
        // cast (((List) o).size()).
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Patient.java", """
                package a;
                public class Patient {}
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Svc.java", """
                package a;
                public class Svc { public void save(Patient p) {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Foo.java", """
                package a;
                public class Foo { public void run() {} public void m() {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { protected Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                import java.util.List;
                public class Caller extends Base {
                    Foo make() { return new Foo(); }
                    void resolvableInherited(Patient p) { svc.save(p); }
                    void resolvableVar() { var x = make(); x.run(); }
                    void resolvableCast(Object o) { ((Foo) o).m(); }
                    void residualProjectLocal() { mystery.run(); }
                    void residualExternal(Object o) { ((List) o).size(); }
                }
                """);

        List<Link> links = run();

        // Resolvable sites mint exactly their edges.
        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .contains(
                        tuple("java.method:a.Caller#resolvableInherited(Patient)", "java.method:a.Svc#save(Patient)"),
                        tuple("java.method:a.Caller#resolvableVar()", "java.method:a.Foo#run()"),
                        tuple("java.method:a.Caller#resolvableCast(Object)", "java.method:a.Foo#m()"));

        // No fabricated edge for either residual.
        assertThat(links).extracting(Link::sourceId)
                .doesNotContain("java.method:a.Caller#residualProjectLocal()",
                        "java.method:a.Caller#residualExternal(Object)");

        // AC4-taxonomy — per-code exact membership (not one aggregate, not size>0):
        // the project-local-unresolved residual (`mystery.run()`) → call_receiver_unresolved;
        // the external residual (`((List) o).size()`) → external_dependency_target.
        assertThat(calls(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                .containsExactlyInAnyOrder("run()");
        assertThat(calls(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .containsExactlyInAnyOrder("size()");
    }

    @Test
    void ambiguousCastTypeMintsNoEdge() throws IOException {
        // AC4-ambiguous — ((Svc) o).save(p) where Svc is an ambiguous simple type (x.Svc / y.Svc) → no edge.
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Patient.java", """
                package a;
                public class Patient {}
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/x/Svc.java", """
                package x;
                public class Svc { public void save(Object p) {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/y/Svc.java", """
                package y;
                public class Svc { public void save(Object p) {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Caller.java", """
                package a;
                public class Caller {
                    void c(Object o, Patient p) { ((Svc) o).save(p); }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:x.Svc#save(Object)", "java.method:y.Svc#save(Object)");
        // The ambiguous cast type is unresolvable → no edge; the residual takes the honest project-local
        // receiver-unresolved path (the cast target is project-local-ambiguous, NOT external) — exact code.
        assertThat(calls(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED))
                .contains("save(.)");
        assertThat(calls(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET))
                .doesNotContain("save(.)");
    }
}
