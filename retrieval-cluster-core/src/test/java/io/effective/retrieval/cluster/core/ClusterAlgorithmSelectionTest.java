package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T013, US3, FR-001a/FR-003/FR-010/FR-011) — the algorithm selector in
 * {@link DefaultClusterIndexingStep}: leiden → Leiden output + {@code clustering.leiden_run} INFO;
 * wcc → WCC output identical to the T002 parity golden; unknown → WCC output + exactly one
 * {@code clustering.algorithm_fallback} WARN and NO throw.
 */
class ClusterAlgorithmSelectionTest {

    private static final String GEN = "gen-selection-test";

    private final DefaultClusterIndexingStep step =
            new DefaultClusterIndexingStep(new ClusteringLinkScope(Map.of(), Map.of()),
                    ClusteringConfig.defaults());

    @Test
    void leidenSelectionProducesLeidenOutputAndEmitsLeidenRun() {
        ClusteringGraph graph = LeidenClusterAlgorithmGoldenTest.twoGroupsBridgeFixture();
        ClusteringConfig config = ClusteringConfig.defaults().withAlgorithm("leiden").withGamma(0.01);
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, String> assignment = step.selectAndAssign(graph, config, GEN, diagnostics::add);

        // Leiden namespaced keys + the exact golden co-clustering
        assertThat(assignment.values()).allMatch(v -> v.startsWith("leiden-"));
        assertThat(assignment.get("A")).isEqualTo(assignment.get("B"));
        assertThat(assignment.get("E")).isEqualTo(assignment.get("F"));
        assertThat(assignment.get("A")).isNotEqualTo(assignment.get("E"));

        // exactly one clustering.leiden_run INFO with the exact stats fields and a non-blank generationId
        List<Diagnostic> leidenRun = byCode(diagnostics, "clustering.leiden_run");
        assertThat(leidenRun).hasSize(1);
        Diagnostic diag = leidenRun.get(0);
        assertThat(diag.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(diag.generationId()).isEqualTo(GEN);
        assertThat(diag.producer()).isEqualTo("clustering");
        assertThat(diag.details()).containsKeys("iterations", "rawClusterCount", "isolatedNodeCount");
        // 8-node fixture is fully connected → 0 isolated nodes; two dense groups → 2 raw clusters
        assertThat(diag.details()).containsEntry("isolatedNodeCount", 0);
        assertThat(diag.details()).containsEntry("rawClusterCount", 2);
        // no fallback warning on a recognized value
        assertThat(byCode(diagnostics, "clustering.algorithm_fallback")).isEmpty();
    }

    @Test
    void wccSelectionReproducesTheParityGoldenExactly() {
        ClusteringGraph graph = WccParityGoldenTest.goldenFixture();
        ClusteringConfig config = ClusteringConfig.defaults().withAlgorithm("wcc");
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, String> assignment = step.selectAndAssign(graph, config, GEN, diagnostics::add);

        // identical grouping to the pre-refactor golden (SC-005)
        assertThat(WccParityGoldenTest.canonicalGrouping(assignment))
                .isEqualTo(WccParityGoldenTest.canonicalGrouping(
                        new WCCClusterAlgorithm().assignComponents(graph, config)));
        // no leiden_run / no fallback on the wcc path
        assertThat(byCode(diagnostics, "clustering.leiden_run")).isEmpty();
        assertThat(byCode(diagnostics, "clustering.algorithm_fallback")).isEmpty();
    }

    @Test
    void unknownAlgorithmFallsBackToWccWithExactlyOneWarnAndNoThrow() {
        ClusteringGraph graph = WccParityGoldenTest.goldenFixture();
        ClusteringConfig config = ClusteringConfig.defaults().withAlgorithm("louvain");
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, String> assignment = step.selectAndAssign(graph, config, GEN, diagnostics::add);

        // identical to the WCC output (fallback ran WCC, did not throw)
        assertThat(WccParityGoldenTest.canonicalGrouping(assignment))
                .isEqualTo(WccParityGoldenTest.canonicalGrouping(
                        new WCCClusterAlgorithm().assignComponents(graph, ClusteringConfig.defaults())));

        // exactly one algorithm_fallback WARN naming the observed value + the wcc fallback
        List<Diagnostic> fallback = byCode(diagnostics, "clustering.algorithm_fallback");
        assertThat(fallback).hasSize(1);
        Diagnostic diag = fallback.get(0);
        assertThat(diag.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diag.details())
                .containsEntry("observedValue", "louvain")
                .containsEntry("fallbackAlgorithm", "wcc");
        // a fallback path emits no leiden_run
        assertThat(byCode(diagnostics, "clustering.leiden_run")).isEmpty();
    }

    @Test
    void caseAndWhitespaceInsensitiveSelection() {
        ClusteringGraph graph = WccParityGoldenTest.goldenFixture();
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, String> wccLike =
                step.selectAndAssign(graph, ClusteringConfig.defaults().withAlgorithm("  WCC  "),
                        GEN, diagnostics::add);
        assertThat(wccLike.values()).noneMatch(v -> v.startsWith("leiden-"));
        assertThat(byCode(diagnostics, "clustering.algorithm_fallback")).isEmpty();
    }

    private static List<Diagnostic> byCode(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> code.equals(d.code())).toList();
    }
}
