package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 236 (T004/T007): graph-fixture tests for the deterministic {@link GraphSmellService}. Each fixture
 * is hand-built with exact, counted degrees + a known module cycle + known instabilities so every assertion
 * pins an exact value. Covers each detector (cycle/hub/unstable), zero-findings, determinism, hub-in-cycle
 * ordering, boundedness + cursor + omittedCount, the kind/scope/minConfidence filters, and the
 * not_indexed-vs-loaded-empty (235) honesty rule.
 */
class GraphSmellServiceTest {

    private static final String GEN = "gen-smell";
    private final GraphSmellService service = new GraphSmellService();

    // ===== detector: dependency.cycle =====

    @Test
    void cyclicModulesYieldCycleFindingsWithStructuralEvidenceAndCycleSize() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.cycle"), 50, null, null));

        assertThat(r.status()).isEqualTo("ok");
        // modA<->modB is the only cycle: BOTH modA and modB are cyclic → two cycle findings.
        assertThat(r.findings()).extracting(SmellFinding::smellKind)
                .containsOnly("dependency.cycle");
        SmellFinding modA = findFor(r, "dependency.cycle", "modA");
        assertThat(modA.severityBand()).isEqualTo("warning");
        assertThat(modA.subjects()).containsExactly("modA");
        assertThat(modA.smellId()).isEqualTo("dependency.cycle:modA");
        assertThat(modA.metrics()).containsEntry("cycleSize", 3).containsEntry("truncated", false);
        assertThat(modA.evidence()).hasSize(1);
        assertThat(modA.evidence().get(0).structural()).isTrue();
        assertThat(modA.evidence().get(0).detail()).isEqualTo("modA -> modB -> modA");
        assertThat(modA.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(modA.followUp()).isNotEmpty();
    }

    // ===== detector: dependency.hub =====

    @Test
    void hubArtifactsYieldHubFindingsWithFanInFanOut() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.hub"), 50, null, null));

        assertThat(r.findings()).extracting(SmellFinding::smellKind).containsOnly("dependency.hub");
        // classInA <-> classInC are linked both ways → each degree 2 → hubs.
        SmellFinding hub = findFor(r, "dependency.hub", CLASS_IN_A);
        assertThat(hub.severityBand()).isEqualTo("info");
        assertThat(hub.metrics()).containsEntry("fanIn", 1).containsEntry("fanOut", 1);
        assertThat(hub.evidence()).hasSize(1);
        // classInA has a source location (InA.java:1) → source evidence (not structural).
        assertThat(hub.evidence().get(0).structural()).isFalse();
        assertThat(hub.evidence().get(0).path()).isEqualTo("InA.java");
    }

    // ===== detector: dependency.unstable =====

    @Test
    void unstableModulesAreTopKAmongDependedUponWithTransparencyMetrics() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.unstable"), 50, null, null));

        assertThat(r.findings()).extracting(SmellFinding::smellKind).containsOnly("dependency.unstable");
        // Depended-upon (afferent>=1): modA (ca=2 from modB,modC; ce=1 → I=1/3), modB (ca=1; ce=1 → I=0.5).
        // modC has afferent 0 → excluded. modB is MORE unstable → rankPosition 1 (instability rank),
        // even though the final DISPLAY order within a kind is smellId ASC (FR-003b) → [modA, modB].
        assertThat(r.findings()).extracting(f -> f.subjects().get(0))
                .containsExactly("modA", "modB");
        SmellFinding modB = findFor(r, "dependency.unstable", "modB");
        assertThat((double) modB.metrics().get("instability")).isEqualTo(0.5);
        assertThat(modB.metrics()).containsEntry("rankPosition", 1)
                .containsEntry("candidateCount", 2)
                .containsEntry("k", GraphSmellService.UNSTABLE_TOP_K)
                .containsEntry("selectionRule", "top-K-by-instability-among-depended-upon-modules");
        assertThat(modB.severityBand()).isEqualTo("warning");
        assertThat(modB.evidence().get(0).structural()).isTrue();
        // modA is the LESS unstable depended-upon module → rankPosition 2.
        SmellFinding modA = findFor(r, "dependency.unstable", "modA");
        assertThat(modA.metrics()).containsEntry("rankPosition", 2);
    }

    @Test
    void unstableTieIsBrokenByModuleIdAscending() {
        // Two depended-upon modules with EQUAL instability (both I=0.5) → tie broken by module id ASC.
        GraphSnapshot g = tiedInstabilityGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.unstable"), 50, null, null));
        assertThat(r.findings()).extracting(f -> f.subjects().get(0))
                .containsExactly("alpha", "beta"); // alpha < beta wins rank 1
    }

    // ===== zero findings (acyclic/no-hub/no-unstable) =====

    @Test
    void acyclicNoHubNoUnstableYieldsNoDependencyFindings() {
        GraphSnapshot g = trivialAcyclicGraph();
        // Feature 268: filtered to the increment-2 dependency.* family — a lonely class legitimately
        // fires the additive artifact.orphan kind at whole-project scope (SC-002 permits new-kind adds);
        // the dependency.* subset stays empty for an acyclic/no-hub/no-unstable graph (parity intent).
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.cycle", "dependency.hub", "dependency.unstable"),
                        50, null, null));
        assertThat(r.status()).isEqualTo("ok");
        assertThat(r.findings()).isEmpty();
        assertThat(r.findingsCount()).isZero();
        assertThat(r.omittedCount()).isZero();
        assertThat(r.nextCursor()).isNull();
    }

    // ===== determinism =====

    @Test
    void detectionIsDeterministicAcrossRepeatedCalls() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult a = service.detectSmells(g, "CURRENT", DetectSmellsRequest.wholeProject());
        DetectSmellsResult b = service.detectSmells(g, "CURRENT", DetectSmellsRequest.wholeProject());
        assertThat(a.findings()).isEqualTo(b.findings());
    }

    // ===== cross-kind ordering: cycle -> unstable -> hub =====

    @Test
    void crossKindOrderingIsCycleThenUnstableThenHub() {
        GraphSnapshot g = cycleHubUnstableGraph();
        // Feature 268: assert the increment-2 precedence over the dependency.* subset (the additive new
        // kinds slot AFTER the trio in the total order; this test pins the unchanged relative trio order).
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.cycle", "dependency.hub", "dependency.unstable"),
                        50, null, null));
        List<String> kinds = r.findings().stream().map(SmellFinding::smellKind).distinct().toList();
        // Whatever kinds are present, their FIRST appearances must follow the precedence cycle<unstable<hub.
        List<String> order = List.of("dependency.cycle", "dependency.unstable", "dependency.hub");
        int prev = -1;
        for (String k : kinds) {
            int idx = order.indexOf(k);
            assertThat(idx).isGreaterThan(prev);
            prev = idx;
        }
    }

    // ===== boundedness: top-K + omittedCount + cursor =====

    @Test
    void boundedToMaxFindingsWithHonestOmittedCountAndCursor() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult all = service.detectSmells(g, "CURRENT", DetectSmellsRequest.wholeProject());
        int total = all.findings().size();
        assertThat(total).isGreaterThan(4);

        // page1: top-2 of the deterministic ordering; honest omittedCount + a continuation cursor.
        DetectSmellsResult page1 = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(), 2, null, null));
        assertThat(page1.findings()).hasSize(2);
        assertThat(page1.findingsCount()).isEqualTo(2);
        assertThat(page1.omittedCount()).isEqualTo(total - 2);
        assertThat(page1.nextCursor()).isEqualTo("offset:2");
        assertThat(page1.findings()).isEqualTo(all.findings().subList(0, 2));

        // page2: the SAME page size (2), resumed from the cursor → next slice [2,4); still more remaining.
        DetectSmellsResult page2 = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(), 2, null, page1.nextCursor()));
        assertThat(page2.findings()).isEqualTo(all.findings().subList(2, 4));
        assertThat(page2.omittedCount()).isEqualTo(total - 4);
        assertThat(page2.nextCursor()).isEqualTo("offset:4");

        // A large cap returns everything in one page with no cursor (final page).
        DetectSmellsResult full = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(), 50, null, null));
        assertThat(full.findings()).isEqualTo(all.findings());
        assertThat(full.omittedCount()).isZero();
        assertThat(full.nextCursor()).isNull();
    }

    @Test
    void cursorPointingPastEndReturnsAnHonestEmptyFinalPage() {
        // Post-impl critique robustness: an offset beyond the current result set (e.g. a cursor minted
        // against a larger prior generation) clamps to the end → empty page, zero omitted, no cursor.
        GraphSnapshot g = cycleHubUnstableGraph();
        int total = service.detectSmells(g, "CURRENT", DetectSmellsRequest.wholeProject()).findings().size();
        DetectSmellsResult past = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(), 10, null, "offset:" + (total + 100)));
        assertThat(past.findings()).isEmpty();
        assertThat(past.findingsCount()).isZero();
        assertThat(past.omittedCount()).isZero();
        assertThat(past.nextCursor()).isNull();
    }

    // ===== filters =====

    @Test
    void smellKindsFilterReturnsOnlyRequestedKinds() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.hub"), 50, null, null));
        assertThat(r.findings()).extracting(SmellFinding::smellKind).containsOnly("dependency.hub");
    }

    @Test
    void scopeModuleRestrictsToThatModule() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("module:modB", Set.of(), 50, null, null));
        assertThat(r.findings()).isNotEmpty();
        assertThat(r.findings()).allSatisfy(f -> assertThat(f.subjects()).contains("modB"));
    }

    @Test
    void scopeArtifactIdRestrictsToThatArtifactsModuleAndDegree() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:" + CLASS_IN_A, Set.of(), 50, null, null));
        // classInA is a hub AND lives in modA (cyclic + unstable): all three kinds attributable.
        assertThat(r.findings()).isNotEmpty();
        assertThat(r.findings()).anySatisfy(f -> assertThat(f.smellKind()).isEqualTo("dependency.hub"));
    }

    @Test
    void minConfidenceFiltersBelowFloor() {
        GraphSnapshot g = cycleHubUnstableGraph();
        // All fixture links are EXACT, so an EXACT floor keeps everything; nothing is below.
        DetectSmellsResult kept = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(), 50, Confidence.EXACT, null));
        assertThat(kept.findings()).isNotEmpty();
        assertThat(kept.findings()).allSatisfy(f -> assertThat(f.confidence()).isEqualTo(Confidence.EXACT));
    }

    @Test
    void minConfidenceDropsHeuristicHubBelowAnInferredFloor() {
        // A hub whose ONLY edges are HEURISTIC → worst-of confidence HEURISTIC → dropped by an INFERRED floor.
        GraphSnapshot g = heuristicHubGraph();
        DetectSmellsResult noFloor = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.hub"), 50, null, null));
        assertThat(noFloor.findings()).isNotEmpty();
        assertThat(noFloor.findings()).allSatisfy(f -> assertThat(f.confidence()).isEqualTo(Confidence.HEURISTIC));

        DetectSmellsResult floored = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("dependency.hub"), 50, Confidence.INFERRED, null));
        assertThat(floored.findings()).isEmpty();
    }

    @Test
    void unknownScopeFormMatchesNothingHonestly() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("bogus-scope-form", Set.of(), 50, null, null));
        assertThat(r.status()).isEqualTo("ok");
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void malformedCursorDecodesToFirstPage() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult fromStart = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(), 50, null, null));
        DetectSmellsResult fromGarbage = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(), 50, null, "not-a-cursor"));
        assertThat(fromGarbage.findings()).isEqualTo(fromStart.findings());
    }

    @Test
    void scopeEchoReflectsTheRequest() {
        GraphSnapshot g = cycleHubUnstableGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("module:modA", Set.of("dependency.cycle"), 7, Confidence.INFERRED, null));
        assertThat(r.scopeEcho()).containsEntry("scope", "module:modA")
                .containsEntry("maxFindings", 7)
                .containsEntry("minConfidence", "INFERRED");
        @SuppressWarnings("unchecked")
        List<String> echoedKinds = (List<String>) r.scopeEcho().get("smellKinds");
        assertThat(echoedKinds).containsExactly("dependency.cycle");
    }

    // ===== not_indexed vs loaded-but-empty (235) =====

    @Test
    void nullSnapshotIsNotIndexed() {
        DetectSmellsResult r = service.detectSmells(null, "NOT_INDEXED", DetectSmellsRequest.wholeProject());
        assertThat(r.status()).isEqualTo("detect_smells.not_indexed");
    }

    @Test
    void loadedButEmptySnapshotIsHonestEmptySuccessNotNotIndexed() {
        GraphSnapshot empty = new GraphSnapshotStore().build(GEN, GEN, List.of(), List.of());
        DetectSmellsResult r = service.detectSmells(empty, "CURRENT", DetectSmellsRequest.wholeProject());
        assertThat(r.status()).isEqualTo("ok");
        assertThat(r.findings()).isEmpty();
    }

    // ===== helpers =====

    private static SmellFinding findFor(DetectSmellsResult r, String kind, String subject) {
        return r.findings().stream()
                .filter(f -> f.smellKind().equals(kind) && f.subjects().contains(subject))
                .findFirst().orElseThrow(() -> new AssertionError("no " + kind + " for " + subject));
    }

    // ===== fixtures =====

    private static final String MOD_A = "build.maven.module:g:modA";
    private static final String MOD_B = "build.maven.module:g:modB";
    private static final String MOD_C = "build.maven.module:g:modC";
    private static final String CLASS_IN_A = "java.class:a.InA";
    private static final String CLASS_IN_B = "java.class:b.InB";
    private static final String CLASS_IN_C = "java.class:c.InC";

    /**
     * modA<->modB cyclic; modC depends on modA only (acyclic). Module declares_dependency edges:
     * modA->modB, modB->modA, modC->modA. So Ce/Ca per module:
     *   modA: ce=1 (->modB), ca=2 (modB,modC) → I=1/3, afferent>=1
     *   modB: ce=1 (->modA), ca=1 (modA)      → I=0.5, afferent>=1
     *   modC: ce=1 (->modA), ca=0             → I=1.0, afferent=0 (NOT a depended-upon candidate)
     * classInA<->classInC linked both ways → degree 2 each → hubs; classInB has zero degree.
     */
    private static GraphSnapshot cycleHubUnstableGraph() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(moduleNode(MOD_A, "modA"));
        arts.add(moduleNode(MOD_B, "modB"));
        arts.add(moduleNode(MOD_C, "modC"));
        arts.add(classInModule(CLASS_IN_A, "InA", "modA"));
        arts.add(classInModule(CLASS_IN_B, "InB", "modB"));
        arts.add(classInModule(CLASS_IN_C, "InC", "modC"));
        List<Link> links = new ArrayList<>();
        links.add(dep(MOD_A, MOD_B));
        links.add(dep(MOD_B, MOD_A));
        links.add(dep(MOD_C, MOD_A));
        links.add(call(CLASS_IN_A, CLASS_IN_C));
        links.add(call(CLASS_IN_C, CLASS_IN_A));
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    /** Two depended-upon modules with EQUAL instability (each ce=1, ca=1 → I=0.5) for the tie-break test. */
    private static GraphSnapshot tiedInstabilityGraph() {
        String a = "build.maven.module:g:alpha";
        String b = "build.maven.module:g:beta";
        List<Artifact> arts = new ArrayList<>();
        arts.add(moduleNode(a, "alpha"));
        arts.add(moduleNode(b, "beta"));
        List<Link> links = new ArrayList<>();
        links.add(dep(a, b)); // alpha ce=1, beta ca=1
        links.add(dep(b, a)); // beta ce=1, alpha ca=1 → both I=0.5, both depended-upon
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    /** Two classes linked both ways by HEURISTIC calls → degree-2 hubs whose worst-of confidence is HEURISTIC. */
    private static GraphSnapshot heuristicHubGraph() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(classInModule("java.class:h.One", "One", "root"));
        arts.add(classInModule("java.class:h.Two", "Two", "root"));
        List<Link> links = new ArrayList<>();
        links.add(heuristicCall("java.class:h.One", "java.class:h.Two"));
        links.add(heuristicCall("java.class:h.Two", "java.class:h.One"));
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private static GraphSnapshot trivialAcyclicGraph() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(classInModule("java.class:x.Lonely", "Lonely", "root"));
        return new GraphSnapshotStore().build(GEN, GEN, arts, List.of());
    }

    private static Artifact moduleNode(String id, String modulePath) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "build.maven.module", modulePath, modulePath, modulePath, modulePath, modulePath,
                "pom.xml:1", Map.of(), "test", GEN, List.of(ev));
    }

    private static Artifact classInModule(String id, String name, String module) {
        Evidence ev = new Evidence("test", name + ".java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", module, name, "com.example." + name, name, name, name + ".java:1",
                Map.of(), "test", GEN, List.of(ev));
    }

    private static Link dep(String from, String to) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("declares_dependency:" + from + "->" + to, from, to, "declares_dependency",
                Confidence.EXACT, "fixture", Map.of(), "test", GEN, List.of(ev));
    }

    private static Link call(String from, String to) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("calls:" + from + "->" + to, from, to, "calls", Confidence.EXACT, "fixture", Map.of(),
                "test", GEN, List.of(ev));
    }

    private static Link heuristicCall(String from, String to) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "s", "fixture", Confidence.HEURISTIC);
        return new Link("calls:" + from + "->" + to, from, to, "calls", Confidence.HEURISTIC, "fixture", Map.of(),
                "test", GEN, List.of(ev));
    }
}
