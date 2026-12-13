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
 * CG5 (Feature 277) — US1 NEGATIVE controls (no-fabrication, FR-002/FR-008): a receiver that the
 * inherited-field walk must NOT type takes the honest path. Each test asserts the specific edge is
 * ABSENT and the {@code java.call_receiver_unresolved} diagnostic is PRESENT — never {@code size>0}.
 * Oracle: data-model.md §E3 visibility + put-order.
 */
class JavaInheritedFieldVisibilityTest {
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

    private void svc(String pkg) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + pkg + "/Svc.java", """
                package %s;
                public class Svc { public void save(Patient p) {} }
                """.formatted(pkg));
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + pkg + "/Patient.java", """
                package %s;
                public class Patient {}
                """.formatted(pkg));
    }

    private void assertNoSvcEdgeAndDiagnostic(List<Link> links, String sourceId) {
        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .doesNotContain(tuple(sourceId, "java.method:a.Svc#save(Patient)"));
        assertThat(receiverUnresolved())
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "save(.)"));
    }

    @Test
    void privateSuperFieldNotInherited() throws IOException {
        // AC1-visibility — `private Svc svc` on Base is NOT inherited → no edge + honest diagnostic.
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { private Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sub.java", """
                package a;
                public class Sub extends Base {
                    void t(Patient p) { svc.save(p); }
                }
                """);

        assertNoSvcEdgeAndDiagnostic(run(), "java.method:a.Sub#t(Patient)");
    }

    @Test
    void crossPackagePackagePrivateSuperFieldNotInherited() throws IOException {
        // AC1-pkg-private — package-private super field in package `a`, subclass in package `b` →
        // not visible across packages → no edge + honest diagnostic.
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/b/Sub.java", """
                package b;
                import a.Base;
                import a.Svc;
                import a.Patient;
                public class Sub extends Base {
                    void t(Patient p) { svc.save(p); }
                }
                """);

        List<Link> links = run();
        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .doesNotContain(tuple("java.method:b.Sub#t(Patient)", "java.method:a.Svc#save(Patient)"));
        assertThat(receiverUnresolved())
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "save(.)"));
    }

    @Test
    void ambiguousFieldTypeSimpleNameNotResolved() throws IOException {
        // AC1-ambiguous — field-type simple name `Svc` has ≥2 project-local candidates with no import/
        // package disambiguation (x.Svc vs y.Svc; the call site's package `a` matches neither, no import) →
        // no type chosen → no edge + honest diagnostic.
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
        // Base's field type `Svc` is an ambiguous simple name (no a.Svc, no import) → unresolvable.
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { protected Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sub.java", """
                package a;
                public class Sub extends Base {
                    void t(Patient p) { svc.save(p); }
                }
                """);

        List<Link> links = run();
        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .doesNotContain(
                        tuple("java.method:a.Sub#t(Patient)", "java.method:x.Svc#save(Object)"),
                        tuple("java.method:a.Sub#t(Patient)", "java.method:y.Svc#save(Object)"));
        assertThat(receiverUnresolved())
                .anySatisfy(d -> assertThat(d.details()).containsEntry("call", "save(.)"));
    }

    @Test
    void methodParamShadowsInheritedField() throws IOException {
        // AC1-localshadow — inherited Svc svc + method param svc:String → param wins → no Svc#... edge.
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { protected Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sub.java", """
                package a;
                public class Sub extends Base {
                    void t(String svc) { svc.length(); }
                }
                """);

        List<Link> links = run();
        assertThat(links).extracting(Link::sourceId)
                .filteredOn(id -> id.equals("java.method:a.Sub#t(String)"))
                .isEmpty(); // length() on String (external) mints no project edge
        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:a.Svc#save(Patient)");
    }

    @Test
    void methodLocalShadowsInheritedField() throws IOException {
        // Local-var-shadow control (spec-gate Optional) — inherited Svc svc + a method-body local
        // String svc → local wins → no Svc#... edge (proves the locals stage of the E3 put-order).
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { protected Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sub.java", """
                package a;
                public class Sub extends Base {
                    void t() { String svc = ""; svc.length(); }
                }
                """);

        List<Link> links = run();
        assertThat(links).extracting(Link::targetId)
                .doesNotContain("java.method:a.Svc#save(Patient)");
    }
}
