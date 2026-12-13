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
import static org.assertj.core.api.Assertions.tuple;

/**
 * CG5 (Feature 277) — US1: inherited supertype-field receivers type and mint the {@code calls} edge.
 * Shadowing-precedence oracle (data-model.md §E3, cited verbatim):
 * {@code local > param > own field > nearer-super field > farther-super field}.
 * Each recovered-edge assertion uses the EXACT source/target id via {@link JavaCallLinkTestFixtures#link}.
 */
class JavaInheritedFieldReceiverTest {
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

    @Test
    void inheritedProtectedFieldReceiverResolves() throws IOException {
        // AC1 — inherited `protected Svc svc` on Base, Sub calls svc.save(p). RED before the supertype walk.
        svc("a");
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

        // The inherited field now types the receiver → exactly the calls edge is minted. Confidence stays
        // at the existing heuristic-lane band for a unique-target resolution (FR-010 — CG5 does not lift the
        // cap; a uniquely-resolved target carries INFERRED, the same as the own-field control).
        Link edge = JavaCallLinkTestFixtures.link(links,
                "java.method:a.Sub#t(Patient)", "java.method:a.Svc#save(Patient)");
        assertThat(edge.confidence()).isIn(Confidence.HEURISTIC, Confidence.INFERRED);
        assertThat(receiverUnresolved())
                .noneSatisfy(d -> assertThat(d.details()).containsEntry("call", "save(.)"));
    }

    @Test
    void ownFieldReceiverResolvesAsPositiveControl() throws IOException {
        // AC1-baseline — the same call SHAPE where svc is declared on Sub ITSELF types via own fields
        // (GREEN both before and after CG5). Isolates the inherited-field walk as the sole new contributor.
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sub.java", """
                package a;
                public class Sub {
                    private Svc svc;
                    void t(Patient p) { svc.save(p); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Sub#t(Patient)", "java.method:a.Svc#save(Patient)")).isNotNull();
        assertThat(receiverUnresolved()).isEmpty();
    }

    @Test
    void ownFieldShadowsInheritedField() throws IOException {
        // AC1-shadow — Sub own field svc:Svc2 shadows inherited Base.svc:Svc → edge targets Svc2#save (E3).
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Svc2.java", """
                package a;
                public class Svc2 { public void save(Patient p) {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { protected Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sub.java", """
                package a;
                public class Sub extends Base {
                    protected Svc2 svc;
                    void t(Patient p) { svc.save(p); }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .contains(tuple("java.method:a.Sub#t(Patient)", "java.method:a.Svc2#save(Patient)"))
                .doesNotContain(tuple("java.method:a.Sub#t(Patient)", "java.method:a.Svc#save(Patient)"));
    }

    @Test
    void grandparentFieldResolvesViaTransitiveWalk() throws IOException {
        // AC1-multilevel — field only on grandparent A (C extends B extends A) → edge via A's field type (E3).
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/A.java", """
                package a;
                public class A { protected Svc svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/B.java", """
                package a;
                public class B extends A {}
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/C.java", """
                package a;
                public class C extends B {
                    void t(Patient p) { svc.save(p); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.C#t(Patient)", "java.method:a.Svc#save(Patient)")).isNotNull();
        assertThat(receiverUnresolved()).isEmpty();
    }

    @Test
    void nearerSupertypeFieldWinsOverFartherSupertype() throws IOException {
        // AC1-supershadow — A#svc:SvcA, B#svc:SvcB, C extends B → edge targets SvcB#save (nearer wins, E3).
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Patient.java", """
                package a;
                public class Patient {}
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/SvcA.java", """
                package a;
                public class SvcA { public void save(Patient p) {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/SvcB.java", """
                package a;
                public class SvcB { public void save(Patient p) {} }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/A.java", """
                package a;
                public class A { protected SvcA svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/B.java", """
                package a;
                public class B extends A { protected SvcB svc; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/C.java", """
                package a;
                public class C extends B {
                    void t(Patient p) { svc.save(p); }
                }
                """);

        List<Link> links = run();

        assertThat(links).extracting(Link::sourceId, Link::targetId)
                .contains(tuple("java.method:a.C#t(Patient)", "java.method:a.SvcB#save(Patient)"))
                .doesNotContain(tuple("java.method:a.C#t(Patient)", "java.method:a.SvcA#save(Patient)"));
    }

    @Test
    void interfaceSupertypeConstantFieldResolves() throws IOException {
        // AC1-interface — interface constant SVC (implicitly public static final) is inherited.
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Iface.java", """
                package a;
                public interface Iface { Svc SVC = null; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Sub.java", """
                package a;
                public class Sub implements Iface {
                    void t(Patient p) { SVC.save(p); }
                }
                """);

        List<Link> links = run();

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:a.Sub#t(Patient)", "java.method:a.Svc#save(Patient)")).isNotNull();
        assertThat(receiverUnresolved()).isEmpty();
    }

    @Test
    void protectedSuperFieldInheritedAcrossPackages() throws IOException {
        // AC1 / FR-002 positive control — a `protected` super field in package `a` IS inherited by a
        // subclass in package `b` (protected/public are always inherited, unlike package-private which the
        // visibility test asserts is NOT cross-package visible). Complements the cross-package NEGATIVE
        // control (package-private) so both arms of the package-relative visibility rule are pinned.
        svc("a");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                public class Base { protected Svc svc; }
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

        assertThat(JavaCallLinkTestFixtures.link(links,
                "java.method:b.Sub#t(Patient)", "java.method:a.Svc#save(Patient)")).isNotNull();
        assertThat(receiverUnresolved())
                .noneSatisfy(d -> assertThat(d.details()).containsEntry("call", "save(.)"));
    }
}
