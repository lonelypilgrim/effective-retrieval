package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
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
 * Feature 089 — resilience + boundary: a file mixing resolvable and unresolvable callsites still emits
 * the good links and diagnoses (never aborts); the lane works through the no-configured-source-root
 * fallback; constructor links carry the feature-084 fields; and a project-local receiver whose member
 * is absent yields no link.
 */
class JavaSymbolSolverResilienceTest {

    private List<Link> indexWithRoots(Path project, Map<String, List<String>> sourceRoots) throws IOException {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-source", Map.of("symbolSolver", true)), List.of(), sourceRoots, "gen");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile)
                .artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaCallLinkExtractor().extract(context);
    }

    private List<Link> index(Path project) throws IOException {
        return indexWithRoots(project, Map.of("java", List.of("src/main/java")));
    }

    private boolean hasMethodLinkTo(List<Link> links, String sourceSuffix, String targetId) {
        return links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .anyMatch(l -> l.sourceId().endsWith(sourceSuffix) && l.targetId().equals(targetId));
    }

    @Test
    void fileMixingResolvableAndUnresolvableEmitsGoodLinkAndContinues(@TempDir Path project) throws IOException {
        w(project, "A.java", "package p;\npublic class A { public void m(){} }\n");
        w(project, "Mixed.java", "package p;\npublic class Mixed {\n"
                + " private final A a = new A();\n"
                + " public void good(){ a.m(); }\n"
                + " public void bad(Unknown u){ u.act(); }\n}\n");
        List<Link> links = index(project);
        // The resolvable callsite still produced its link despite the unresolvable sibling method.
        assertThat(hasMethodLinkTo(links, "Mixed#good()", "java.method:p.A#m()")).isTrue();
        assertThat(links.stream().anyMatch(l -> l.sourceId().endsWith("Mixed#bad(Unknown)")
                && "method".equals(String.valueOf(l.fields().get("callKind"))))).isFalse();
    }

    @Test
    void laneWorksThroughNoConfiguredSourceRootFallback(@TempDir Path project) throws IOException {
        // No sourceRoots configured → the resolver falls back to src/main/java; the lane still resolves.
        w(project, "A.java", "package p;\npublic class A { public void m(){} }\n");
        w(project, "B.java", "package p;\npublic class B { private final A a = new A(); public void c(){ a.m(); } }\n");
        List<Link> links = indexWithRoots(project, Map.of());
        assertThat(hasMethodLinkTo(links, "B#c()", "java.method:p.A#m()")).isTrue();
    }

    @Test
    void constructorLinkCarriesFeature084Fields(@TempDir Path project) throws IOException {
        w(project, "Thing.java", "package p;\npublic class Thing { public Thing(){} }\n");
        w(project, "Maker.java", "package p;\npublic class Maker { public Thing make(){ return new Thing(); } }\n");
        List<Link> links = index(project);
        Link ctor = links.stream()
                .filter(l -> "constructor".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.sourceId().endsWith("Maker#make()"))
                .findFirst().orElseThrow();
        assertThat(ctor.targetId()).isEqualTo("java.constructor:p.Thing#<init>()");
        assertThat(ctor.fields()).containsEntry("resolutionStrategy", "symbol-solver");
        assertThat(ctor.fields()).containsEntry("candidateCount", 1);
        assertThat(ctor.fields().get("candidateIds")).isEqualTo(List.of("java.constructor:p.Thing#<init>()"));
    }

    @Test
    void interfaceWithSingleImplementorButImplementorMissingMethodKeepsInterfaceTarget(@TempDir Path project)
            throws IOException {
        // The implementor inherits the method from an abstract base rather than declaring it; the 064
        // override only fires when the implementor itself declares the override, so the interface method
        // remains the resolved target (no spurious redirect).
        w(project, "Svc.java", "package p;\npublic interface Svc { String run(); }\n");
        w(project, "AbstractSvc.java", "package p;\npublic abstract class AbstractSvc { public String run(){ return \"a\"; } }\n");
        w(project, "RealSvc.java", "package p;\npublic class RealSvc extends AbstractSvc implements Svc {}\n");
        w(project, "Caller.java", "package p;\npublic class Caller {\n"
                + " private final Svc svc = new RealSvc();\n"
                + " public String c(){ return svc.run(); } }\n");
        List<Link> links = index(project);
        boolean interfaceTarget = links.stream()
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .anyMatch(l -> l.sourceId().endsWith("Caller#c()")
                        && l.targetId().equals("java.method:p.Svc#run()"));
        assertThat(interfaceTarget).isTrue();
    }

    private void w(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/p").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
