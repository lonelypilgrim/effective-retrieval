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
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 089 — exact diagnostic-contract + extra type-system coverage for the enabled lane: the
 * feature-084 honesty diagnostics carry the right code / severity / producer / classification details;
 * varargs, array, generic-bounded, and enum receivers resolve to the canonical project ids; and the
 * malformed-flag path keeps the lane OFF (hand-rolled path) while still emitting the WARN.
 */
class JavaSymbolSolverDiagnosticContractTest {

    private List<Diagnostic> diagnostics;

    private List<Link> index(Path project, Map<String, Object> javaSourceSettings) throws IOException {
        Map<String, List<String>> sourceRoots = Map.of("java", List.of("src/main/java"));
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-source", javaSourceSettings), List.of(), sourceRoots, "gen");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile)
                .artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        this.diagnostics = context.diagnostics();
        return links;
    }

    private Diagnostic diagnostic(String code) {
        return diagnostics.stream().filter(d -> d.code().equals(code)).findFirst()
                .orElseThrow(() -> new AssertionError("No diagnostic " + code + " in "
                        + diagnostics.stream().map(Diagnostic::code).toList()));
    }

    private Link methodLink(List<Link> links, String sourceSuffix) {
        return links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.sourceId().endsWith(sourceSuffix))
                .findFirst().orElseThrow(() -> new AssertionError("No method link from " + sourceSuffix));
    }

    @Test
    void externalReceiverDiagnosticHasInfoSeverityAndExternalClassification(@TempDir Path project) throws IOException {
        w(project, "Ext.java", "package p;\nimport java.util.ArrayList;\nimport java.util.List;\n"
                + "public class Ext { public int n(){ List<String> l = new ArrayList<>(); l.add(\"a\"); return l.size(); } }\n");
        index(project, Map.of("symbolSolver", true));
        Diagnostic d = diagnostic("java.external_dependency_target");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("java-source");
        assertThat(d.details()).containsEntry("classification", "external");
    }

    @Test
    void unresolvedReceiverDiagnosticHasWarnSeverityAndProjectLocalClassification(@TempDir Path project)
            throws IOException {
        w(project, "Broken.java", "package p;\npublic class Broken { public void go(Mystery m){ m.act(); } }\n");
        index(project, Map.of("symbolSolver", true));
        // Mystery is unknown; the solver throws → honest unresolved (project-local-looking) diagnostic.
        Diagnostic d = diagnostic("java.call_receiver_unresolved");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.details()).containsEntry("classification", "project-local");
    }

    @Test
    void ambiguousDiagnosticListsTheResolvedType(@TempDir Path project) throws IOException {
        w(project, "a/Thing.java", "package p.a;\npublic class Thing { public void act(){} }\n");
        w(project, "b/Thing.java", "package p.b;\npublic class Thing { public void act(){} }\n");
        w(project, "User.java", "package p;\nimport p.a.Thing;\npublic class User { public void u(Thing t){ t.act(); } }\n");
        List<Link> links = index(project, Map.of("symbolSolver", true));
        assertThat(links.stream().anyMatch(l -> l.sourceId().endsWith("User#u(Thing)"))).isFalse();
        Diagnostic d = diagnostic("java.ambiguous_call_reference");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(String.valueOf(d.details().get("candidates"))).contains("p.a.Thing");
    }

    @Test
    void varargsMethodResolvesToVarargsSignature(@TempDir Path project) throws IOException {
        w(project, "Joiner.java", "package p;\npublic class Joiner { public String join(String... parts){ return \"\"; } }\n");
        w(project, "Caller.java", "package p;\npublic class Caller {\n"
                + " private final Joiner joiner = new Joiner();\n"
                + " public String c(){ return joiner.join(\"a\", \"b\"); }\n}\n");
        List<Link> links = index(project, Map.of("symbolSolver", true));
        Link link = methodLink(links, "Caller#c()");
        assertThat(link.targetId()).isEqualTo("java.method:p.Joiner#join(String...)");
    }

    @Test
    void arrayParameterMethodResolves(@TempDir Path project) throws IOException {
        w(project, "Sink.java", "package p;\npublic class Sink { public void accept(int[] xs){} }\n");
        w(project, "Caller.java", "package p;\npublic class Caller {\n"
                + " private final Sink sink = new Sink();\n"
                + " public void c(){ sink.accept(new int[]{1}); }\n}\n");
        List<Link> links = index(project, Map.of("symbolSolver", true));
        Link link = methodLink(links, "Caller#c()");
        assertThat(link.targetId()).isEqualTo("java.method:p.Sink#accept(int[])");
    }

    @Test
    void enumReceiverMethodResolves(@TempDir Path project) throws IOException {
        w(project, "Color.java", "package p;\npublic enum Color { RED, BLUE; public String label(){ return name(); } }\n");
        w(project, "Caller.java", "package p;\npublic class Caller {\n"
                + " public String c(){ Color color = Color.RED; return color.label(); } }\n");
        List<Link> links = index(project, Map.of("symbolSolver", true));
        Link link = methodLink(links, "Caller#c()");
        assertThat(link.targetId()).isEqualTo("java.method:p.Color#label()");
    }

    @Test
    void malformedFlagKeepsLaneOffButStillWarns(@TempDir Path project) throws IOException {
        w(project, "A.java", "package p;\npublic class A { public void m(){} }\n");
        w(project, "B.java", "package p;\npublic class B { private final A a = new A(); public void c(){ a.m(); } }\n");
        List<Link> links = index(project, Map.of("symbolSolver", "not-a-bool"));
        // Lane OFF (hand-rolled path) → exact-member strategy, not symbol-solver.
        Link link = methodLink(links, "B#c()");
        assertThat(link.fields().get("resolutionStrategy")).isEqualTo("exact-member");
        assertThat(diagnostics.stream().map(Diagnostic::code)).contains("java-source.malformed_settings");
    }

    @Test
    void boundedGenericMethodResolvesToBaseDeclaration(@TempDir Path project) throws IOException {
        w(project, "Repo.java", "package p;\npublic class Repo<T extends Number> { public void store(T t){} }\n");
        w(project, "IntRepo.java", "package p;\npublic class IntRepo extends Repo<Integer> {}\n");
        w(project, "User.java", "package p;\npublic class User {\n"
                + " private final IntRepo repo = new IntRepo();\n"
                + " public void u(){ repo.store(1); } }\n");
        List<Link> links = index(project, Map.of("symbolSolver", true));
        Link link = methodLink(links, "User#u()");
        assertThat(link.targetId()).isEqualTo("java.method:p.Repo#store(T)");
    }

    private void w(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/p").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
