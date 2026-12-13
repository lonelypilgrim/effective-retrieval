package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (US1 — T010/T011/T013a/T024a, FR-001..FR-004/FR-003a/FR-007). The artifact-scope roll-up:
 * a java.class subject rolls up member + module-neighborhood findings; a java.method subject rolls up its
 * own + the declaring-class module neighborhood ONLY (no sibling, no declaring-class-subject); an unknown
 * or non-class/method id matches nothing; a member-sourced link.dangling finding rolls up by its resolvable
 * member subject (the linkType: token ignored).
 */
class GraphSmellScopeRollupTest {

    private final GraphSmellService service = new GraphSmellService();

    private static final String CLASS_C = "java.class:C";
    private static final String METHOD_X = "java.method:C#x";
    private static final String METHOD_H = "java.method:C#h";

    @Test
    void classScopeRollsUpMemberHubAndModuleCycleFindings() {
        GraphSnapshot g = classWithMemberHubAndModuleCycle();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:" + CLASS_C, Set.of(), 50, null, null));

        // The cycle finding (subject = module path "modA") rolls up via the class's declaring module, AND
        // the hub finding on the declared member method X rolls up via the member union.
        assertThat(r.findings()).anySatisfy(f -> {
            assertThat(f.smellKind()).isEqualTo("dependency.cycle");
            assertThat(f.subjects()).containsExactly("modA");
        });
        assertThat(r.findings()).anySatisfy(f -> {
            assertThat(f.smellKind()).isEqualTo("dependency.hub");
            assertThat(f.subjects()).containsExactly(METHOD_X); // the member method X rolled up via declares.
        });
    }

    @Test
    void cleanClassScopeReturnsZeroFindings() {
        // A clean class: has 1 inbound (not an orphan), acyclic module, declares no smelly members, and is
        // crowded out of the top-25 hub set by 26 higher-degree nodes so the hub heuristic does not flag it.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaClass("java.class:Clean", "Clean", "modClean"));
        arts.add(Smell268Fixtures.javaClass("java.class:CleanCaller", "CleanCaller", "modClean"));
        links.add(Smell268Fixtures.calls("java.class:CleanCaller", "java.class:Clean")); // Clean fanIn=1.
        // 26 mutually-calling noise classes (degree 2 each) so Clean (degree 1) ranks 27th → not a hub.
        for (int i = 0; i < 26; i++) {
            arts.add(Smell268Fixtures.javaClass("java.class:N" + i, "N" + i, "modClean"));
        }
        for (int i = 0; i < 26; i++) {
            links.add(Smell268Fixtures.calls("java.class:N" + i, "java.class:N" + ((i + 1) % 26)));
        }
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:Clean", Set.of(), 50, null, null));
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void methodScopeRollsUpOwnAndModuleNeighborhoodButNotSiblingHubOrDeclaringClassSubject() {
        GraphSnapshot g = methodScopeGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:" + METHOD_X, Set.of(), 50, null, null));

        // The sibling method H is a hub; it MUST NOT surface under method X's scope.
        assertThat(r.findings()).noneSatisfy(f -> assertThat(f.subjects()).contains(METHOD_H));
        // A finding whose subject is the declaring CLASS id MUST NOT surface (declaring-class-subject negative).
        assertThat(r.findings()).noneSatisfy(f -> assertThat(f.subjects()).containsExactly(CLASS_C));
        // X's module neighborhood (the modA cycle) DOES roll up.
        assertThat(r.findings()).anySatisfy(f -> assertThat(f.smellKind()).isEqualTo("dependency.cycle"));
    }

    @Test
    void unknownArtifactIdAndNonClassMethodKindMatchNothing() {
        GraphSnapshot g = classWithMemberHubAndModuleCycle();
        // No such artifact.
        assertThat(service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:DoesNotExist", Set.of(), 50, null, null))
                .findings()).isEmpty();
        // A module id used as artifactId (kind build.maven.module, neither class nor method) → match nothing.
        assertThat(service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:build.maven.module:g:modA", Set.of(), 50, null, null))
                .findings()).isEmpty();
    }

    @Test
    void memberSourcedDanglingFindingRollsUpUnderDeclaringClassAndIsAbsentForUnrelatedClass() {
        // A link.dangling finding with subjects [methodId, "linkType:reads"] must roll up under the
        // declaring class via the resolvable methodId subject (FR-003a), and be absent for an unrelated class.
        List<Artifact> arts = new ArrayList<>();
        arts.add(Smell268Fixtures.javaClass(CLASS_C, "C", "modA"));
        arts.add(Smell268Fixtures.javaMethod(METHOD_X, "x", "modA"));
        arts.add(Smell268Fixtures.javaClass("java.class:Other", "Other", "modB"));
        List<Link> links = new ArrayList<>();
        links.add(Smell268Fixtures.declares(CLASS_C, METHOD_X));
        // a dropped reads link whose SOURCE is the member method X (target absent → captured drop).
        links.add(Smell268Fixtures.danglingLink(METHOD_X, "db.table:Absent", "reads", Confidence.INFERRED,
                "M.xml", 3));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
        EdgeTypeRegistry registry = registryWith(new EdgeTypeDeclaration("reads", "", "varies", 1, true));

        DetectSmellsResult underClass = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:" + CLASS_C, Set.of("link.dangling"), 50, null, null),
                registry, EntrypointKindRegistry.empty());
        assertThat(underClass.findings()).hasSize(1);
        assertThat(underClass.findings().get(0).subjects()).contains(METHOD_X, "linkType:reads");

        DetectSmellsResult underOther = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:Other", Set.of("link.dangling"), 50, null, null),
                registry, EntrypointKindRegistry.empty());
        assertThat(underOther.findings()).isEmpty();
    }

    // ===== fixtures =====

    /**
     * Class C (module modA) declares method X; X is a degree-2 hub (X<->Y both ways). modA<->modB is a
     * module cycle. Also a Clean class in non-cyclic modC.
     */
    private static GraphSnapshot classWithMemberHubAndModuleCycle() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(moduleNode("build.maven.module:g:modA", "modA"));
        arts.add(moduleNode("build.maven.module:g:modB", "modB"));
        arts.add(moduleNode("build.maven.module:g:modC", "modC"));
        arts.add(Smell268Fixtures.javaClass(CLASS_C, "C", "modA"));
        arts.add(Smell268Fixtures.javaMethod(METHOD_X, "x", "modA"));
        arts.add(Smell268Fixtures.javaMethod("java.method:Y#y", "y", "modA"));
        arts.add(Smell268Fixtures.javaClass("java.class:Clean", "Clean", "modC"));
        arts.add(Smell268Fixtures.javaClass("java.class:CleanCaller", "CleanCaller", "modC"));
        List<Link> links = new ArrayList<>();
        links.add(dep("build.maven.module:g:modA", "build.maven.module:g:modB"));
        links.add(dep("build.maven.module:g:modB", "build.maven.module:g:modA"));
        links.add(Smell268Fixtures.declares(CLASS_C, METHOD_X));
        // X<->Y both ways → X degree 2 → hub.
        links.add(Smell268Fixtures.calls(METHOD_X, "java.method:Y#y"));
        links.add(Smell268Fixtures.calls("java.method:Y#y", METHOD_X));
        // Give Clean an inbound reference so it is NOT an orphan; modC is acyclic and Clean declares no
        // smelly members → truly clean (its only finding-worthy property would be orphan, now suppressed).
        links.add(Smell268Fixtures.calls("java.class:CleanCaller", "java.class:Clean"));
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }

    /** Class C declares X AND sibling H; H is a hub. modA<->modB cycle. */
    private static GraphSnapshot methodScopeGraph() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(moduleNode("build.maven.module:g:modA", "modA"));
        arts.add(moduleNode("build.maven.module:g:modB", "modB"));
        arts.add(Smell268Fixtures.javaClass(CLASS_C, "C", "modA"));
        arts.add(Smell268Fixtures.javaMethod(METHOD_X, "x", "modA"));
        arts.add(Smell268Fixtures.javaMethod(METHOD_H, "h", "modA"));
        arts.add(Smell268Fixtures.javaMethod("java.method:Z#z", "z", "modA"));
        List<Link> links = new ArrayList<>();
        links.add(dep("build.maven.module:g:modA", "build.maven.module:g:modB"));
        links.add(dep("build.maven.module:g:modB", "build.maven.module:g:modA"));
        links.add(Smell268Fixtures.declares(CLASS_C, METHOD_X));
        links.add(Smell268Fixtures.declares(CLASS_C, METHOD_H));
        // H<->Z both ways → H degree 2 → hub (the sibling whose finding must NOT surface under X).
        links.add(Smell268Fixtures.calls(METHOD_H, "java.method:Z#z"));
        links.add(Smell268Fixtures.calls("java.method:Z#z", METHOD_H));
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }

    private static Artifact moduleNode(String id, String modulePath) {
        io.effective.retrieval.core.api.model.Evidence ev = new io.effective.retrieval.core.api.model.Evidence(
                "test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "build.maven.module", modulePath, modulePath, modulePath, modulePath, modulePath,
                "pom.xml:1", java.util.Map.of(), "test", Smell268Fixtures.GEN, List.of(ev));
    }

    private static Link dep(String from, String to) {
        io.effective.retrieval.core.api.model.Evidence ev = new io.effective.retrieval.core.api.model.Evidence(
                "test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("declares_dependency:" + from + "->" + to, from, to, "declares_dependency",
                Confidence.EXACT, "fixture", java.util.Map.of(), "test", Smell268Fixtures.GEN, List.of(ev));
    }

    private static EdgeTypeRegistry registryWith(EdgeTypeDeclaration declaration) {
        PluginDescriptor descriptor = new PluginDescriptor("p", "1", List.of(), List.of(), List.of(),
                List.of(declaration.name()), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(declaration));
        return EdgeTypeRegistry.build(List.of(descriptor), null);
    }
}
