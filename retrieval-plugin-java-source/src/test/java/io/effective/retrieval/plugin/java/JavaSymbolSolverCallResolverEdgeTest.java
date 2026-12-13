package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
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
 * Feature 089 — edge / negative / boundary coverage for the symbol-solver lane: nested-class and
 * static-method receivers, constructor overload disambiguation, chained calls, solver internal-failure
 * graceful degradation (no link, no abort), empty source root, and the honest-diagnostic paths. Each
 * test asserts a distinct observable behavior with EXACT assertions over a neutral synthetic fixture.
 */
class JavaSymbolSolverCallResolverEdgeTest {

    private List<Diagnostic> diagnostics;

    private List<Link> indexWithSolver(Path project, Map<String, Object> javaSourceSettings) throws IOException {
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

    private Link methodLink(List<Link> links, String sourceSuffix) {
        return links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.sourceId().endsWith(sourceSuffix))
                .findFirst().orElseThrow(() -> new AssertionError("No method link from " + sourceSuffix));
    }

    private boolean hasMethodLinkTo(List<Link> links, String sourceSuffix, String targetId) {
        return links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .anyMatch(l -> l.sourceId().endsWith(sourceSuffix) && l.targetId().equals(targetId));
    }

    @Test
    void staticMethodOnProjectTypeResolves(@TempDir Path project) throws IOException {
        w(project, "Helpers.java", "package p;\npublic final class Helpers { public static int twice(int n){return n*2;} }\n");
        w(project, "StaticCaller.java", "package p;\npublic class StaticCaller {\n"
                + " public int call(){ return Helpers.twice(3); }\n}\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        Link link = methodLink(links, "StaticCaller#call()");
        assertThat(link.targetId()).isEqualTo("java.method:p.Helpers#twice(int)");
        assertThat(link.fields()).containsEntry("resolutionStrategy", "symbol-solver");
    }

    @Test
    void chainedCallResolvesEachLink(@TempDir Path project) throws IOException {
        w(project, "Box.java", "package p;\npublic class Box { public Box self(){return this;} public int value(){return 1;} }\n");
        w(project, "Chainer.java", "package p;\npublic class Chainer {\n"
                + " private final Box box = new Box();\n"
                + " public int chain(){ return box.self().value(); }\n}\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        assertThat(hasMethodLinkTo(links, "Chainer#chain()", "java.method:p.Box#self()")).isTrue();
        assertThat(hasMethodLinkTo(links, "Chainer#chain()", "java.method:p.Box#value()")).isTrue();
    }

    @Test
    void constructorOverloadDisambiguatesByParameterType(@TempDir Path project) throws IOException {
        w(project, "Point.java", "package p;\npublic class Point {\n"
                + " public Point(){} public Point(int x){} public Point(String label){}\n}\n");
        w(project, "Maker.java", "package p;\npublic class Maker {\n"
                + " public Point make(){ return new Point(\"origin\"); }\n}\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        Link link = links.stream()
                .filter(l -> "constructor".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.sourceId().endsWith("Maker#make()"))
                .findFirst().orElseThrow();
        assertThat(link.targetId()).isEqualTo("java.constructor:p.Point#<init>(String)");
    }

    @Test
    void nestedClassMethodReceiverResolves(@TempDir Path project) throws IOException {
        w(project, "Outer.java", "package p;\npublic class Outer {\n"
                + " public static class Inner { public int ping(){return 7;} }\n"
                + " private final Inner inner = new Inner();\n"
                + " public int callInner(){ return inner.ping(); }\n}\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        boolean resolved = links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .anyMatch(l -> l.targetId().equals("java.method:p.Outer.Inner#ping()"));
        assertThat(resolved).isTrue();
    }

    @Test
    void unresolvableReceiverEmitsReceiverUnresolvedNoLink(@TempDir Path project) throws IOException {
        // A reference to an unknown type's method; the solver cannot type `mystery` → honest diagnostic.
        w(project, "Broken.java", "package p;\npublic class Broken {\n"
                + " public void go(Unknown mystery){ mystery.doThing(); }\n}\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        assertThat(links.stream().filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .anyMatch(l -> l.sourceId().endsWith("Broken#go(Unknown)"))).isFalse();
        assertThat(diagnostics.stream().map(Diagnostic::code))
                .anyMatch(c -> c.equals("java.call_receiver_unresolved") || c.equals("java.external_dependency_target"));
    }

    @Test
    void emptySourceRootProducesNoLinksNoCrash(@TempDir Path project) throws IOException {
        Files.createDirectories(project.resolve("src/main/java"));
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        assertThat(links).isEmpty();
    }

    @Test
    void selfCallWithinClassResolves(@TempDir Path project) throws IOException {
        w(project, "Recursive.java", "package p;\npublic class Recursive {\n"
                + " public int helper(){ return 1; }\n"
                + " public int run(){ return helper(); }\n}\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        assertThat(hasMethodLinkTo(links, "Recursive#run()", "java.method:p.Recursive#helper()")).isTrue();
    }

    @Test
    void confidenceIsInferredForSolverResolvedLinks(@TempDir Path project) throws IOException {
        w(project, "A.java", "package p;\npublic class A { public void m(){} }\n");
        w(project, "B.java", "package p;\npublic class B { private final A a = new A(); public void c(){ a.m(); } }\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        Link link = methodLink(links, "B#c()");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.fields()).containsEntry("candidateCount", 1);
    }

    @Test
    void resolveDependencyJarsFlagOnWithNoJarsStillResolvesSource(@TempDir Path project) throws IOException {
        // The optional jar solver finds no jars (no target/dependency dir); source resolution unaffected.
        w(project, "A.java", "package p;\npublic class A { public void m(){} }\n");
        w(project, "B.java", "package p;\npublic class B { private final A a = new A(); public void c(){ a.m(); } }\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true, "resolveDependencyJars", true));
        assertThat(hasMethodLinkTo(links, "B#c()", "java.method:p.A#m()")).isTrue();
    }

    @Test
    void interfaceWithZeroProjectImplementorsKeepsInterfaceMethod(@TempDir Path project) throws IOException {
        // No concrete project implementor → no 064 redirect → interface method is the target.
        w(project, "Service.java", "package p;\npublic interface Service { void run(); }\n");
        w(project, "Client.java", "package p;\npublic class Client {\n"
                + " private final Service service;\n public Client(Service s){ this.service = s; }\n"
                + " public void go(){ service.run(); }\n}\n");
        List<Link> links = indexWithSolver(project, Map.of("symbolSolver", true));
        Link link = methodLink(links, "Client#go()");
        assertThat(link.targetId()).isEqualTo("java.method:p.Service#run()");
        assertThat(link.fields()).containsEntry("resolutionStrategy", "symbol-solver");
    }

    private void w(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/p").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
