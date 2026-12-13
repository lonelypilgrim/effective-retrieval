package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 225: graph-fixture tests for the deterministic {@link ReviewSmellDetector}. Each fixture is built
 * with exact, hand-counted degrees and a known module cycle so every assertion pins an exact value (no
 * {@code size > 0}, no vacuous assertions). Covers AC1 (hub), AC2 (cycle), AC3 (both, ordered), AC4 (neither),
 * AC5 (anchor activation), AC7 (determinism).
 */
class ReviewSmellDetectorTest {

    private final ReviewSmellDetector detector = new ReviewSmellDetector();

    // ===== AC1: a degree-hub class in an ACYCLIC module → exactly one dependency.hub finding =====

    @Test
    void hubClassInAcyclicModuleYieldsExactlyOneHubFinding() {
        // modC depends on modA (modA<->modB cyclic), modC itself is NOT in a cycle. classInC has degree 2
        // (calls classInA out + classInA calls it in) → top-N hub in this tiny graph.
        GraphSnapshot g = hubAndCycleGraph();
        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(g);

        List<Map<String, Object>> findings = detector.detect(g, facts, CLASS_IN_C, "modC");

        assertThat(findings).hasSize(1);
        Map<String, Object> hub = findings.get(0);
        assertThat(hub.get("smellKind")).isEqualTo("dependency.hub");
        assertThat(hub.get("artifactId")).isEqualTo(CLASS_IN_C);
        assertThat(hub.get("smellId")).isEqualTo("dependency.hub:" + CLASS_IN_C);
        assertThat(hub.get("severity")).isEqualTo("info");
        @SuppressWarnings("unchecked")
        Map<String, Object> metrics = (Map<String, Object>) hub.get("metrics");
        assertThat(metrics).containsExactly(Map.entry("afferent", 1), Map.entry("efferent", 1));
        assertThat(hub.get("evidence")).isNull(); // hub findings carry no evidence list
    }

    // ===== AC2: a class in a cyclic module that is NOT a hub → exactly one dependency.cycle finding =====

    @Test
    void cyclicModuleNonHubClassYieldsExactlyOneCycleFinding() {
        // classInB lives in modB (modA<->modB cyclic) and has ZERO calls edges → degree 0 → never a hub.
        GraphSnapshot g = hubAndCycleGraph();
        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(g);

        List<Map<String, Object>> findings = detector.detect(g, facts, CLASS_IN_B, "modB");

        assertThat(findings).hasSize(1);
        Map<String, Object> cycle = findings.get(0);
        assertThat(cycle.get("smellKind")).isEqualTo("dependency.cycle");
        assertThat(cycle.get("artifactId")).isEqualTo(CLASS_IN_B);
        assertThat(cycle.get("smellId")).isEqualTo("dependency.cycle:" + CLASS_IN_B);
        assertThat(cycle.get("severity")).isEqualTo("warning");
        // modB -> modA -> modB closed cycle path (deterministic, start→…→start).
        assertThat(cycle.get("evidence")).isEqualTo(List.of("modB", "modA", "modB"));
        @SuppressWarnings("unchecked")
        Map<String, Object> metrics = (Map<String, Object>) cycle.get("metrics");
        assertThat(metrics).containsExactly(Map.entry("cycleLength", 3)); // path.size() == 3 (D8)
        assertThat(String.valueOf(cycle.get("explanation"))).contains("modB").contains("module-scoped");
    }

    // ===== AC3: a class that is BOTH a hub AND in a cyclic module → both findings, ordered cycle-then-hub ===

    @Test
    void hubInCyclicModuleYieldsBothFindingsCycleThenHub() {
        // classInA: in modA (cyclic) AND degree 2 (hub). Both kinds fire, in the documented order.
        GraphSnapshot g = hubAndCycleGraph();
        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(g);

        List<Map<String, Object>> findings = detector.detect(g, facts, CLASS_IN_A, "modA");

        assertThat(findings).hasSize(2);
        assertThat(findings).extracting(f -> f.get("smellKind"))
                .containsExactly("dependency.cycle", "dependency.hub");
        assertThat(findings.get(0).get("artifactId")).isEqualTo(CLASS_IN_A);
        assertThat(findings.get(0).get("evidence")).isEqualTo(List.of("modA", "modB", "modA"));
        assertThat(findings.get(1).get("artifactId")).isEqualTo(CLASS_IN_A);
        @SuppressWarnings("unchecked")
        Map<String, Object> hubMetrics = (Map<String, Object>) findings.get(1).get("metrics");
        assertThat(hubMetrics).containsExactly(Map.entry("afferent", 1), Map.entry("efferent", 1));
    }

    // ===== AC4: neither a hub nor in a cyclic module → empty findings =====

    @Test
    void nonHubAcyclicClassYieldsNoFindings() {
        // classLoner: module "root" (no module node → acyclic/unknown) AND zero degree → neither kind fires.
        GraphSnapshot g = hubAndCycleGraph();
        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(g);

        assertThat(detector.detect(g, facts, CLASS_LONER, "root")).isEmpty();
    }

    // ===== AC5: feeding detector findings through anchorIds pass-3 surfaces the smell artifactIds =====

    @Test
    void detectorFindingsBecomeSmellAnchorsThroughAnchorIdsPassThree() {
        GraphSnapshot g = hubAndCycleGraph();
        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(g);
        List<Map<String, Object>> findings = detector.detect(g, facts, CLASS_IN_A, "modA");
        TargetReview target = new TargetReview(CLASS_IN_A, null, null, null, null,
                new io.effective.retrieval.core.api.model.review.SmellsSection(findings, true));

        // No structure / coverage → only pass-3 (smells) contributes; both findings carry artifactId=classInA,
        // so the anchor list is exactly that id twice (anchorIds does NOT de-dup; the selector does).
        List<String> anchors = AssembleReviewContextService.anchorIds(List.of(target), id -> List.of());
        assertThat(anchors).containsExactly(CLASS_IN_A, CLASS_IN_A);
    }

    // ===== AC7: determinism — two detect() calls on the same fixture yield equal findings =====

    @Test
    void detectionIsDeterministicAcrossRepeatedCalls() {
        GraphSnapshot g = hubAndCycleGraph();
        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(g);
        assertThat(detector.detect(g, facts, CLASS_IN_A, "modA"))
                .isEqualTo(detector.detect(g, facts, CLASS_IN_A, "modA"));
    }

    // ===== fixture =====

    private static final String MOD_A = "build.maven.module:g:modA";
    private static final String MOD_B = "build.maven.module:g:modB";
    private static final String MOD_C = "build.maven.module:g:modC";
    private static final String CLASS_IN_A = "java.class:a.InA";
    private static final String CLASS_IN_B = "java.class:b.InB";
    private static final String CLASS_IN_C = "java.class:c.InC";
    private static final String CLASS_LONER = "java.class:x.Loner";

    /**
     * modA<->modB cyclic; modC depends on modA only (acyclic). classInA (modA) and classInC (modC) are linked
     * to each other (degree 2 each → hubs); classInB (modB) and classLoner (root) have zero degree (non-hubs).
     */
    private static GraphSnapshot hubAndCycleGraph() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(moduleNode(MOD_A, "modA"));
        arts.add(moduleNode(MOD_B, "modB"));
        arts.add(moduleNode(MOD_C, "modC"));
        arts.add(classInModule(CLASS_IN_A, "InA", "modA"));
        arts.add(classInModule(CLASS_IN_B, "InB", "modB"));
        arts.add(classInModule(CLASS_IN_C, "InC", "modC"));
        arts.add(classInModule(CLASS_LONER, "Loner", "root"));
        List<Link> links = new ArrayList<>();
        links.add(dep(MOD_A, MOD_B));
        links.add(dep(MOD_B, MOD_A));
        links.add(dep(MOD_C, MOD_A));
        links.add(call(CLASS_IN_A, CLASS_IN_C));
        links.add(call(CLASS_IN_C, CLASS_IN_A));
        return new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN, arts, links);
    }

    private static Artifact moduleNode(String id, String modulePath) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "build.maven.module", modulePath, modulePath, modulePath, modulePath, modulePath,
                "pom.xml:1", Map.of(), "test", ReviewFixtures.GEN, List.of(ev));
    }

    private static Artifact classInModule(String id, String name, String module) {
        Evidence ev = new Evidence("test", name + ".java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", module, name, "com.example." + name, name, name, name + ".java:1",
                Map.of(), "test", ReviewFixtures.GEN, List.of(ev));
    }

    private static Link dep(String from, String to) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("declares_dependency:" + from + "->" + to, from, to, "declares_dependency",
                Confidence.EXACT, "fixture", Map.of(), "test", ReviewFixtures.GEN, List.of(ev));
    }

    private static Link call(String from, String to) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("calls:" + from + "->" + to, from, to, "calls", Confidence.EXACT, "fixture", Map.of(),
                "test", ReviewFixtures.GEN, List.of(ev));
    }
}
