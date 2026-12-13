package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T016/T017/T018/T018a — US2 coverage.untested-impact, FR-008/FR-009/FR-012b/FR-013).
 * A {@code java.class}/{@code java.method} node whose reverse-impact count is {@code >=}
 * {@code UNTESTED_IMPACT_MIN_COUNT=25} AND that no test reaches by CALL EVIDENCE (feature 334 tightened
 * 268's original "zero covering tests" gate — a naming-only match no longer silences it) fires exactly
 * one finding; the
 * boundary (24 vs 25) is inclusive; the count equals {@code findImpacted}; confidence is worst-of the
 * DIRECT inbound edges with a zero-direct-inbound fallback; the subject domain excludes non-coverage kinds.
 */
class UntestedImpactDetectorTest {

    private final GraphSmellService service = new GraphSmellService();
    private static final int DEPTH = RetrievalControls.defaults().maxDepth();

    @Test
    void firesAtThresholdExactlyWithZeroCoveringTestsAndExactMetricsAndEvidence() {
        GraphSnapshot g = subjectWithDistinctCallers("java.method:target", 25, Confidence.EXACT);
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));

        assertThat(r.findings()).hasSize(1);
        SmellFinding f = r.findings().get(0);
        assertThat(f.smellKind()).isEqualTo("coverage.untested-impact");
        assertThat(f.smellId()).isEqualTo("coverage.untested-impact:java.method:target");
        assertThat(f.subjects()).containsExactly("java.method:target");
        assertThat(f.metrics()).containsEntry("impactCount", 25)
                .containsEntry("callEvidenceTests", 0)   // 334 FR-003: the split is always emitted…
                .containsEntry("namingOnlyTests", 0)
                .containsEntry("coveringTests", 0)       // …and the total is honest, not a constant.
                .containsEntry("threshold", 25);
        assertThat(f.severityBand()).isEqualTo("warning");
        assertThat(f.confidence()).isEqualTo(Confidence.EXACT);
        // Subject-declaration evidence (the method's own declaration line), NOT an impact-witness path.
        assertThat(f.evidence()).hasSize(1);
        assertThat(f.evidence().get(0).structural()).isFalse();
        assertThat(f.evidence().get(0).path()).isEqualTo("target.java");
        assertThat(f.evidence().get(0).lineStart()).isEqualTo(12);
        assertThat(f.evidence().get(0).lineEnd()).isEqualTo(14);
    }

    @Test
    void oneBelowThresholdDoesNotFire() {
        GraphSnapshot g = subjectWithDistinctCallers("java.method:target", 24, Confidence.EXACT);
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));
        assertThat(r.findings()).isEmpty();
    }

    /**
     * <strong>Amended by feature 334 (FR-001).</strong> This case originally used a naming-only
     * {@code tests} edge and asserted no finding — i.e. it encoded the tier-blind rule that a name match
     * counts as coverage. That rule is the defect 334 removed (measured silencing 153 high-impact artifacts
     * across four corpora), so the fixture now uses CALL evidence: a test that actually calls the subject.
     * The intent of the case — "something covers it, so do not fire" — is unchanged and still pinned. The
     * naming-only counterpart now lives in {@code UntestedImpactTierTest} asserting the opposite outcome.
     */
    @Test
    void coveredHighImpactNodeDoesNotFire() {
        // 25 callers (impact 25) PLUS a calls edge FROM a test method → call-evidence coverage > 0.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        for (int i = 0; i < 25; i++) {
            String caller = "java.method:caller" + i;
            arts.add(Smell268Fixtures.javaMethod(caller, "caller" + i, "root"));
            links.add(Smell268Fixtures.calls(caller, "java.method:target"));
        }
        arts.add(Smell268Fixtures.testMethod("test.junit.method:Test#t", "t"));
        links.add(Smell268Fixtures.calls("test.junit.method:Test#t", "java.method:target"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void impactCountEqualsFindImpactedHopsSizeAtTheSameDepth() {
        GraphSnapshot g = subjectWithDistinctCallers("java.method:target", 25, Confidence.EXACT);
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));
        int reportedImpact = (int) r.findings().get(0).metrics().get("impactCount");
        int oracle = new GraphTraversalService().findImpacted(g, "java.method:target", DEPTH).hops().size();
        assertThat(reportedImpact).isEqualTo(oracle).isEqualTo(25);
    }

    @Test
    void worstOfConfidenceIsKeyedToDirectInboundEdges() {
        // 25 direct callers, one of which is HEURISTIC → finding confidence is HEURISTIC (worst-of direct).
        GraphSnapshot g = subjectWithDistinctCallers("java.method:target", 25, Confidence.HEURISTIC);
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));
        assertThat(r.findings().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void transitiveOnlyImpactPathHasWellDefinedConfidenceFromDirectInbound() {
        // FR-012b: impact may come from a multi-hop reverse chain (target <- mid <- 24 callers); the COUNT
        // is transitive (25 = mid + 24 callers) but confidence is keyed to the DIRECT inbound edge (mid).
        // Here the single direct inbound (mid -> target) is HEURISTIC, so the finding is HEURISTIC even
        // though the bulk of the impact arrives transitively — pinning the direct-edge rule, not the
        // full transitive edge set. The fallback to subject-own confidence is the defensive guard for the
        // structurally-degenerate zero-direct-inbound case; with any direct inbound present the band is
        // always well-defined (never undefined), so minConfidence filtering is deterministic.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod("java.method:target", "target", "root"));
        arts.add(Smell268Fixtures.javaMethod("java.method:mid", "mid", "root"));
        links.add(Smell268Fixtures.calls("java.method:mid", "java.method:target", Confidence.HEURISTIC));
        for (int i = 0; i < 24; i++) {
            String caller = "java.method:c" + i;
            arts.add(Smell268Fixtures.javaMethod(caller, "c" + i, "root"));
            links.add(Smell268Fixtures.calls(caller, "java.method:mid"));
        }
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));
        SmellFinding target = r.findings().stream()
                .filter(f -> f.subjects().contains("java.method:target")).findFirst().orElseThrow();
        assertThat((int) target.metrics().get("impactCount")).isEqualTo(25);
        assertThat(target.confidence()).isEqualTo(Confidence.HEURISTIC); // worst-of DIRECT inbound (mid).
    }

    @Test
    void highImpactNodeOfNonCoverageKindDoesNotFire() {
        // A config.bean (not java.class/java.method) with 25 reverse-impact callers → outside the subject
        // domain → no coverage.untested-impact finding (TQ (11)).
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.node("config.bean:b", "config.bean", "b", "root"));
        for (int i = 0; i < 25; i++) {
            String caller = "java.method:caller" + i;
            arts.add(Smell268Fixtures.javaMethod(caller, "caller" + i, "root"));
            links.add(Smell268Fixtures.calls(caller, "config.bean:b"));
        }
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));
        assertThat(r.findings()).isEmpty();
    }

    // ===== fixtures =====

    /** A subject with {@code callerCount} distinct direct callers (impact == callerCount), zero coverage. */
    private static GraphSnapshot subjectWithDistinctCallers(String subjectId, int callerCount,
                                                            Confidence oneCallerConfidence) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaMethod(subjectId, "target", "root"));
        for (int i = 0; i < callerCount; i++) {
            String caller = "java.method:caller" + i;
            arts.add(Smell268Fixtures.javaMethod(caller, "caller" + i, "root"));
            // Make exactly the first caller carry the chosen confidence (so worst-of can be exercised).
            Confidence c = i == 0 ? oneCallerConfidence : Confidence.EXACT;
            links.add(Smell268Fixtures.calls(caller, subjectId, c));
        }
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }
}
