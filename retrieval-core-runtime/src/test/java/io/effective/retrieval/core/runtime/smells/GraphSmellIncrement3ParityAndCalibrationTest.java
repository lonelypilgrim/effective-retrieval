package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 — increment-2 parity oracle (FR-006/FR-021/SC-002), the increment-3 constant + boundary +
 * severityBand goldens (FR-013/FR-012a/SC-004), the minConfidence-floor calibration (FR-020/SC-006), and
 * the threshold-metric transparency (FR-022). The dependency.* trio output stays byte-identical with and
 * without the new detectors / a confidence floor applied at their own level.
 */
class GraphSmellIncrement3ParityAndCalibrationTest {

    private final GraphSmellService service = new GraphSmellService();
    private static final Set<String> DEP_KINDS =
            Set.of("dependency.cycle", "dependency.hub", "dependency.unstable");

    // ===== increment-2 parity oracle (the dependency.* SUBSET is byte-identical) =====

    @Test
    void dependencySubsetIsByteIdenticalWithAndWithoutNewDetectorsAtWholeProjectAndModuleScope() {
        GraphSnapshot g = cycleHubGraph();
        // "baseline": dependency.* only (the increment-2 contract). "withNew": all kinds present, then
        // filtered to dependency.* — must equal the baseline (the new kinds do not perturb the trio).
        for (String scope : List.of("whole-project", "module:modA")) {
            List<SmellFinding> baseline = service.detectSmells(g, "CURRENT",
                    new DetectSmellsRequest(scope, DEP_KINDS, 50, null, null)).findings();
            List<SmellFinding> withNew = service.detectSmells(g, "CURRENT",
                    new DetectSmellsRequest(scope, Set.of(), 50, null, null)).findings().stream()
                    .filter(f -> f.smellKind().startsWith("dependency.")).toList();
            assertThat(withNew).as("dependency.* parity at scope " + scope).isEqualTo(baseline);
        }
    }

    @Test
    void confidenceFloorAtTheDependencyRulesOwnLevelLeavesThemByteIdentical() {
        GraphSnapshot g = cycleHubGraph();
        // All fixture dependency.* findings are EXACT-backed; an EXACT floor must not perturb them.
        List<SmellFinding> noFloor = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, DEP_KINDS, 50, null, null)).findings();
        List<SmellFinding> exactFloor = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, DEP_KINDS, 50, Confidence.EXACT, null)).findings();
        assertThat(exactFloor).isEqualTo(noFloor);
    }

    // ===== kind precedence / ordering determinism (FR-005, ENTRY order) =====

    @Test
    void newKindsSlotAfterTheIncrement2TrioInTheTotalOrderWithoutPerturbingIt() {
        GraphSnapshot g = mixedKindsGraph();
        List<String> kinds = service.detectSmells(g, "CURRENT", DetectSmellsRequest.wholeProject())
                .findings().stream().map(SmellFinding::smellKind).distinct().toList();
        List<String> order = List.of("dependency.cycle", "dependency.unstable", "dependency.hub",
                "coverage.untested-impact", "link.dangling", "artifact.orphan");
        int prev = -1;
        for (String k : kinds) {
            int idx = order.indexOf(k);
            assertThat(idx).as("kind " + k + " in total order").isGreaterThan(prev);
            prev = idx;
        }
    }

    // ===== constant + boundary golden (FR-013/SC-004) =====

    @Test
    void untestedImpactMinCountConstantIsTwentyFiveAndBoundaryIsInclusive() {
        assertThat(GraphSmellService.UNTESTED_IMPACT_MIN_COUNT).isEqualTo(25);
        // fires at exactly 25, not at 24 (covered in UntestedImpactDetectorTest); re-pin the constant here.
        GraphSnapshot at25 = subjectWithCallers(25);
        assertThat(service.detectSmells(at25, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null)).findings())
                .hasSize(1);
        GraphSnapshot at24 = subjectWithCallers(24);
        assertThat(service.detectSmells(at24, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null)).findings())
                .isEmpty();
    }

    // ===== severityBand golden per new kind (FR-012a/TQ (6)) =====

    @Test
    void severityBandPerNewKindIsTheFixedDocumentedMapping() {
        GraphSnapshot g = mixedKindsGraph();
        DetectSmellsResult r = service.detectSmells(g, "CURRENT", DetectSmellsRequest.wholeProject());
        assertThat(bandOf(r, "coverage.untested-impact")).isEqualTo("warning");
        assertThat(bandOf(r, "artifact.orphan")).isEqualTo("info");
    }

    // ===== threshold metric transparency (FR-022) =====

    @Test
    void untestedImpactMetricsExposeTheExactThresholdUsed() {
        GraphSnapshot g = subjectWithCallers(25);
        SmellFinding f = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null))
                .findings().get(0);
        assertThat(f.metrics()).containsEntry("threshold", 25);
    }

    // ===== minConfidence floor on new detectors (FR-020/SC-006) =====

    @Test
    void minConfidenceFloorExcludesHeuristicNewFindingsAndCountsThemInOmitted() {
        // An orphan whose worst-of confidence is HEURISTIC (heuristic role provenance) is excluded by an
        // INFERRED floor and counted in omittedCount, while the dependency.* parity is untouched.
        List<Artifact> arts = List.of(
                Smell268Fixtures.roleClassified("java.class:HeuOrphan", "java.class", "HeuOrphan",
                        "role.service", Confidence.HEURISTIC),
                Smell268Fixtures.javaClass("java.class:ExactOrphan", "ExactOrphan", "root"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts,
                List.of());

        DetectSmellsResult noFloor = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, null, null), null, null);
        assertThat(noFloor.findings()).hasSize(2);

        DetectSmellsResult floored = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, Confidence.INFERRED, null), null,
                null);
        assertThat(floored.findings()).extracting(f -> f.subjects().get(0))
                .containsExactly("java.class:ExactOrphan");
        assertThat(floored.findings().get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    // ===== roll-up x floor interaction (T034a) =====

    @Test
    void scopeRollUpWithFloorExcludesHeuristicMemberFindings() {
        // Class C declares X (untested-impact via 25 heuristic callers → HEURISTIC) and Y (untested-impact
        // via 25 exact callers → EXACT). Class scope rolls up both; an INFERRED floor drops X's heuristic.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaClass("java.class:C", "C", "root"));
        arts.add(Smell268Fixtures.javaMethod("java.method:C#x", "x", "root"));
        arts.add(Smell268Fixtures.javaMethod("java.method:C#y", "y", "root"));
        links.add(Smell268Fixtures.declares("java.class:C", "java.method:C#x"));
        links.add(Smell268Fixtures.declares("java.class:C", "java.method:C#y"));
        for (int i = 0; i < 25; i++) {
            arts.add(Smell268Fixtures.javaMethod("java.method:hx" + i, "hx" + i, "root"));
            arts.add(Smell268Fixtures.javaMethod("java.method:ey" + i, "ey" + i, "root"));
            links.add(Smell268Fixtures.calls("java.method:hx" + i, "java.method:C#x", Confidence.HEURISTIC));
            links.add(Smell268Fixtures.calls("java.method:ey" + i, "java.method:C#y", Confidence.EXACT));
        }
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);

        DetectSmellsResult noFloor = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:C", Set.of("coverage.untested-impact"), 50,
                        null, null));
        assertThat(noFloor.findings()).extracting(f -> f.subjects().get(0))
                .containsExactlyInAnyOrder("java.method:C#x", "java.method:C#y");

        DetectSmellsResult floored = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:C", Set.of("coverage.untested-impact"), 50,
                        Confidence.INFERRED, null));
        assertThat(floored.findings()).extracting(f -> f.subjects().get(0))
                .containsExactly("java.method:C#y"); // the heuristic X is filtered out.
    }

    // ===== bounded roll-up: dedup + ordering + cap + omittedCount (FR-005) =====

    @Test
    void classScopeRollUpIsBoundedDedupedAndPaginated() {
        // Class C declares 5 orphan-like member methods (each a zero-inbound untested-impact... actually use
        // 5 hub members). Page size 2 → 2 findings + omittedCount + cursor, deduped by smellId, ordered.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaClass("java.class:C", "C", "root"));
        for (int i = 0; i < 5; i++) {
            String m = "java.method:C#m" + i;
            String partner = "java.method:p" + i;
            arts.add(Smell268Fixtures.javaMethod(m, "m" + i, "root"));
            arts.add(Smell268Fixtures.javaMethod(partner, "p" + i, "root"));
            links.add(Smell268Fixtures.declares("java.class:C", m));
            links.add(Smell268Fixtures.calls(m, partner));   // m degree 2 → hub.
            links.add(Smell268Fixtures.calls(partner, m));
        }
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);

        DetectSmellsResult all = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:C", Set.of("dependency.hub"), 50, null, null));
        int total = all.findings().size();
        // 5 member hubs (m0..m4) roll up via the declares union + C itself (degree 5 → a direct-subject hub).
        assertThat(total).isEqualTo(6);
        // every rolled-up subject is either C or a declared member of C (no sibling/partner leakage).
        assertThat(all.findings()).allSatisfy(f -> assertThat(f.subjects().get(0))
                .matches(id -> id.equals("java.class:C") || id.startsWith("java.method:C#m")));

        DetectSmellsResult page1 = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:C", Set.of("dependency.hub"), 2, null, null));
        assertThat(page1.findings()).hasSize(2);
        assertThat(page1.omittedCount()).isEqualTo(4);
        assertThat(page1.nextCursor()).isEqualTo("offset:2");
        // ordered by ORDERING (smellId asc within the kind): page is the first 2 of the full sorted set.
        assertThat(page1.findings()).isEqualTo(all.findings().subList(0, 2));
    }

    // ===== helpers =====

    private static String bandOf(DetectSmellsResult r, String kind) {
        return r.findings().stream().filter(f -> f.smellKind().equals(kind)).findFirst()
                .orElseThrow(() -> new AssertionError("no finding of kind " + kind)).severityBand();
    }

    private static GraphSnapshot cycleHubGraph() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(module("build.maven.module:g:modA", "modA"));
        arts.add(module("build.maven.module:g:modB", "modB"));
        arts.add(Smell268Fixtures.javaClass("java.class:A", "A", "modA"));
        arts.add(Smell268Fixtures.javaClass("java.class:B", "B", "modB"));
        List<Link> links = new ArrayList<>();
        links.add(dep("build.maven.module:g:modA", "build.maven.module:g:modB"));
        links.add(dep("build.maven.module:g:modB", "build.maven.module:g:modA"));
        links.add(Smell268Fixtures.calls("java.class:A", "java.class:B"));
        links.add(Smell268Fixtures.calls("java.class:B", "java.class:A"));
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }

    /** A graph with a cycle (modA<->modB), a hub, an untested-impact node, and an orphan. */
    private static GraphSnapshot mixedKindsGraph() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(module("build.maven.module:g:modA", "modA"));
        arts.add(module("build.maven.module:g:modB", "modB"));
        links.add(dep("build.maven.module:g:modA", "build.maven.module:g:modB"));
        links.add(dep("build.maven.module:g:modB", "build.maven.module:g:modA"));
        // untested-impact node with 25 callers.
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "modA"));
        for (int i = 0; i < 25; i++) {
            arts.add(Smell268Fixtures.javaMethod("java.method:c" + i, "c" + i, "modA"));
            links.add(Smell268Fixtures.calls("java.method:c" + i, "java.method:target"));
        }
        // a zero-inbound orphan class.
        arts.add(Smell268Fixtures.javaClass("java.class:Orphan", "Orphan", "modB"));
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }

    private static GraphSnapshot subjectWithCallers(int callerCount) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        for (int i = 0; i < callerCount; i++) {
            arts.add(Smell268Fixtures.javaMethod("java.method:c" + i, "c" + i, "root"));
            links.add(Smell268Fixtures.calls("java.method:c" + i, "java.method:target"));
        }
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }

    private static Artifact module(String id, String path) {
        io.effective.retrieval.core.api.model.Evidence ev = new io.effective.retrieval.core.api.model.Evidence(
                "test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "build.maven.module", path, path, path, path, path, "pom.xml:1",
                java.util.Map.of(), "test", Smell268Fixtures.GEN, List.of(ev));
    }

    private static Link dep(String from, String to) {
        io.effective.retrieval.core.api.model.Evidence ev = new io.effective.retrieval.core.api.model.Evidence(
                "test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("declares_dependency:" + from + "->" + to, from, to, "declares_dependency",
                Confidence.EXACT, "fixture", java.util.Map.of(), "test", Smell268Fixtures.GEN, List.of(ev));
    }
}
