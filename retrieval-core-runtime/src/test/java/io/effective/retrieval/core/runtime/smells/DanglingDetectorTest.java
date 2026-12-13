package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T020/T021/T022/T023 — US2 link.dangling, FR-010/FR-011/FR-012b). Opted-in dropped links
 * surface ONE finding per (source, type) with sorted aggregated droppedTargetIds, ordered evidence,
 * worst-of confidence, and the no_opt_in / dropped_set_unavailable diagnostics. Unmarked link types are
 * never reported.
 */
class DanglingDetectorTest {

    private final GraphSmellService service = new GraphSmellService();

    @Test
    void optedInDropFiresOneFindingWithExactSubjectsMetricsEvidenceConfidence() {
        GraphSnapshot g = graphWithDrops(List.of(
                Smell268Fixtures.danglingLink("java.class:A", "db.table:Absent", "reads",
                        Confidence.INFERRED, "Mapper.xml", 42)));
        EdgeTypeRegistry registry = registryWith(optedIn("reads"));

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);

        assertThat(r.findings()).hasSize(1);
        SmellFinding f = r.findings().get(0);
        assertThat(f.smellKind()).isEqualTo("link.dangling");
        // subjects = sorted(["java.class:A", "linkType:reads"]) → java.class:A < linkType:reads.
        assertThat(f.subjects()).containsExactly("java.class:A", "linkType:reads");
        assertThat(f.metrics()).containsEntry("linkType", "reads")
                .containsEntry("droppedCount", 1)
                .containsEntry("droppedTargetIdsTruncated", false);
        assertThat(f.metrics().get("droppedTargetIds")).isEqualTo(List.of("db.table:Absent"));
        assertThat(f.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(f.severityBand()).isEqualTo("warning");
        assertThat(f.evidence()).hasSize(1);
        assertThat(f.evidence().get(0).structural()).isFalse();
        assertThat(f.evidence().get(0).path()).isEqualTo("Mapper.xml");
        assertThat(f.evidence().get(0).lineStart()).isEqualTo(42);
    }

    @Test
    void unmarkedLinkTypeDropIsNotReported() {
        GraphSnapshot g = graphWithDrops(List.of(
                Smell268Fixtures.danglingLink("java.class:A", "db.table:Absent", "reads",
                        Confidence.INFERRED, "Mapper.xml", 42)));
        // The registry declares 'reads' but does NOT opt it in; also opt in a DIFFERENT type so the
        // no_opt_in diagnostic does not short-circuit (we are isolating the per-type opt-in filter).
        EdgeTypeRegistry registry = registryWith(notOptedIn("reads"), optedIn("writes"));

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void twoDropsSameSourceAndTypeAggregateIntoOneFindingWithSortedTargets() {
        GraphSnapshot g = graphWithDrops(List.of(
                Smell268Fixtures.danglingLink("java.class:A", "db.table:Z", "reads", Confidence.EXACT, "M.xml", 5),
                Smell268Fixtures.danglingLink("java.class:A", "db.table:A", "reads", Confidence.HEURISTIC,
                        "M.xml", 9)));
        EdgeTypeRegistry registry = registryWith(optedIn("reads"));

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);

        assertThat(r.findings()).hasSize(1);
        SmellFinding f = r.findings().get(0);
        assertThat(f.metrics()).containsEntry("droppedCount", 2);
        assertThat(f.metrics().get("droppedTargetIds")).isEqualTo(List.of("db.table:A", "db.table:Z"));
        // Worst-of across ALL constituent drops (EXACT + HEURISTIC) → HEURISTIC.
        assertThat(f.confidence()).isEqualTo(Confidence.HEURISTIC);
        // Evidence list ordered by droppedTargetIds ascending: db.table:A (line 9) then db.table:Z (line 5).
        assertThat(f.evidence()).hasSize(2);
        assertThat(f.evidence().get(0).lineStart()).isEqualTo(9);
        assertThat(f.evidence().get(1).lineStart()).isEqualTo(5);
    }

    @Test
    void twoDropsDifferentSourcesYieldTwoDistinctFindings() {
        GraphSnapshot g = graphWithDrops(List.of(
                Smell268Fixtures.danglingLink("java.class:A", "db.table:X", "reads", Confidence.EXACT, "M.xml", 1),
                Smell268Fixtures.danglingLink("java.class:B", "db.table:Y", "reads", Confidence.EXACT, "M.xml", 2)));
        EdgeTypeRegistry registry = registryWith(optedIn("reads"));

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);
        assertThat(r.findings()).hasSize(2);
        assertThat(r.findings()).extracting(f -> f.subjects().get(0))
                .containsExactlyInAnyOrder("java.class:A", "java.class:B");
    }

    @Test
    void dropsAboveTheEvidenceCapTruncateDeterministicallyWithTrueDroppedCount() {
        List<Link> drops = new ArrayList<>();
        int n = GraphSmellService.EVIDENCE_CAP + 7;
        for (int i = 0; i < n; i++) {
            // zero-padded target ids so lexicographic sort is the numeric order.
            String t = String.format("db.table:t%04d", i);
            drops.add(Smell268Fixtures.danglingLink("java.class:A", t, "reads", Confidence.EXACT, "M.xml", i + 1));
        }
        GraphSnapshot g = graphWithDrops(drops);
        EdgeTypeRegistry registry = registryWith(optedIn("reads"));

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);

        assertThat(r.findings()).hasSize(1);
        SmellFinding f = r.findings().get(0);
        assertThat(f.metrics()).containsEntry("droppedCount", n)
                .containsEntry("droppedTargetIdsTruncated", true);
        @SuppressWarnings("unchecked")
        List<String> ids = (List<String>) f.metrics().get("droppedTargetIds");
        assertThat(ids).hasSize(GraphSmellService.EVIDENCE_CAP);
        assertThat(ids.get(0)).isEqualTo("db.table:t0000"); // deterministic sorted prefix.
        assertThat(f.evidence()).hasSize(GraphSmellService.EVIDENCE_CAP);
    }

    @Test
    void smellIdIsSortedSubjectsEvenWhenSourceSortsAfterLinkTypeToken() {
        // A source id that sorts AFTER "linkType:" lexicographically pins the sorted-subjects identity.
        GraphSnapshot g = graphWithDrops(List.of(
                Smell268Fixtures.danglingLink("zzz.source:S", "db.table:Absent", "reads",
                        Confidence.EXACT, "M.xml", 1)));
        EdgeTypeRegistry registry = registryWith(optedIn("reads"));
        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);

        assertThat(r.findings()).hasSize(1);
        SmellFinding f = r.findings().get(0);
        // sorted(["zzz.source:S", "linkType:reads"]) = ["linkType:reads", "zzz.source:S"].
        assertThat(f.subjects()).containsExactly("linkType:reads", "zzz.source:S");
        assertThat(f.smellId()).isEqualTo("link.dangling:linkType:reads:zzz.source:S");
    }

    @Test
    void twoOptedInTypesFromOneSourceYieldTwoDistinctSmellIds() {
        GraphSnapshot g = graphWithDrops(List.of(
                Smell268Fixtures.danglingLink("java.class:A", "db.table:X", "reads", Confidence.EXACT, "M.xml", 1),
                Smell268Fixtures.danglingLink("java.class:A", "db.table:Y", "writes", Confidence.EXACT, "M.xml", 2)));
        EdgeTypeRegistry registry = registryWith(optedIn("reads"), optedIn("writes"));

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);
        assertThat(r.findings()).hasSize(2);
        assertThat(r.findings()).extracting(SmellFinding::smellId)
                .containsExactlyInAnyOrder("link.dangling:java.class:A:linkType:reads",
                        "link.dangling:java.class:A:linkType:writes");
    }

    @Test
    void noLinkTypeOptsInYieldsZeroFindingsPlusNoOptInDiagnostic() {
        GraphSnapshot g = graphWithDrops(List.of(
                Smell268Fixtures.danglingLink("java.class:A", "db.table:X", "reads", Confidence.EXACT, "M.xml", 1)));
        EdgeTypeRegistry registry = registryWith(notOptedIn("reads"));

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);
        assertThat(r.findings()).isEmpty();
        assertThat(r.diagnostics()).extracting(Diagnostic::code)
                .contains("detect_smells.dangling.no_opt_in");
    }

    @Test
    void droppedSetUnavailableYieldsAnHonestDiagnosticNoCrashNoSilentZero() {
        // A snapshot WITHOUT dropped-link capture (the default abstraction) → dropped_set_unavailable.
        GraphSnapshot noCapture = new NoCaptureSnapshot();
        EdgeTypeRegistry registry = registryWith(optedIn("reads"));
        DetectSmellsResult r = service.detectSmells(noCapture, "CURRENT",
                new DetectSmellsRequest(null, Set.of("link.dangling"), 50, null, null), registry, null);
        assertThat(r.findings()).isEmpty();
        assertThat(r.diagnostics()).extracting(Diagnostic::code)
                .contains("detect_smells.dangling.dropped_set_unavailable");
    }

    // ===== fixtures =====

    private static GraphSnapshot graphWithDrops(List<Link> drops) {
        List<Artifact> arts = new ArrayList<>();
        // Distinct present source artifacts so the drop's SOURCE exists (only the TARGET is absent → dropped).
        arts.add(Smell268Fixtures.javaClass("java.class:A", "A", "root"));
        arts.add(Smell268Fixtures.javaClass("java.class:B", "B", "root"));
        arts.add(Smell268Fixtures.node("zzz.source:S", "zzz.source", "S", "root"));
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, drops);
    }

    private static EdgeTypeRegistry registryWith(EdgeTypeDeclaration... declarations) {
        List<EdgeTypeDeclaration> decls = List.of(declarations);
        List<String> names = decls.stream().map(EdgeTypeDeclaration::name).toList();
        PluginDescriptor descriptor = new PluginDescriptor("p", "1", List.of(), List.of(), List.of(), names,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), decls);
        return EdgeTypeRegistry.build(List.of(descriptor), null);
    }

    private static EdgeTypeDeclaration optedIn(String type) {
        return new EdgeTypeDeclaration(type, "", "varies", 1, true);
    }

    private static EdgeTypeDeclaration notOptedIn(String type) {
        return new EdgeTypeDeclaration(type, "", "varies", 1, false);
    }

    /** A capture-unavailable snapshot (relies on GraphSnapshot defaults) with a non-empty artifact set. */
    private static final class NoCaptureSnapshot implements GraphSnapshot {
        @Override public String schemaVersion() {
            return "v1";
        }

        @Override public String artifactGenerationId() {
            return "g";
        }

        @Override public String graphGenerationId() {
            return "g";
        }

        @Override public long artifactCount() {
            return 1;
        }

        @Override public long linkCount() {
            return 0;
        }

        @Override public java.util.Optional<Artifact> artifact(String id) {
            return java.util.Optional.empty();
        }

        @Override public boolean exists(String id) {
            return false;
        }

        @Override public Iterable<Artifact> artifacts() {
            return List.of(Smell268Fixtures.javaClass("java.class:Only", "Only", "root"));
        }

        @Override public Iterable<String> neighborsOut(String id) {
            return List.of();
        }

        @Override public Iterable<String> neighborsIn(String id) {
            return List.of();
        }

        @Override public Iterable<Link> linksFrom(String id) {
            return List.of();
        }

        @Override public Iterable<Link> linksTo(String id) {
            return List.of();
        }

        @Override public Iterable<Link> linksUnboundedScan() {
            return List.of();
        }
    }
}
