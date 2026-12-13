package contract;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 T019a + T020 (janitor): this test originally pinned the
 * {@code RetrievalService.java:602-603} "Query-local BM25 text match" branch
 * (score=0.5, matchPhase=BM25, matchedFields=["searchableText"]) emitted when
 * no Lucene index was configured and the artifact's {@code searchableText}
 * contained the query substring. FR-008 removed that branch because graph-
 * derived artifacts now carry empty {@code searchableText} (FR-004), so the
 * branch would silently return false for everything.
 *
 * <p>The {@code bm25FalsePositiveRisk} diagnostic on
 * {@code RetrievalService.java:858} is RETAINED but its triggering NARROWS
 * to Lucene-emitted BM25 results (SC-012). This test was rewritten to
 * verify the **new** contract:
 * <ul>
 *   <li>When Lucene is unavailable AND the artifact only matches via
 *       the deleted searchableText path, the response is empty and the
 *       diagnostic surface is {@code retrieval.no_results} (not
 *       {@code retrieval.bm25_false_positive_risk}).</li>
 *   <li>The diagnostic-narrowing assertion is owned by
 *       {@code Bm25FalsePositiveRiskAfterRemovalTest} (T012, in
 *       retrieval-core-runtime) which exercises the Lucene-only BM25 path.</li>
 * </ul>
 */
class AdvisoryOnlyDiagnosticsContractTest {
    @Test
    void searchableTextOnlyMatchYieldsNoResultsAfterFr008Removal() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(artifact()));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("legacy table",
                null, null, null);

        // After T019a (FR-008): the per-artifact "Query-local BM25 text match"
        // branch is gone. Without Lucene, "legacy table" no longer matches
        // anything in this fixture (name="LegacyReport", qualifiedName=
        // "com.acme.LegacyReport" — neither contains "legacy table").
        assertThat(response.data()).isEmpty();
        // No-results diagnostic, NOT bm25_false_positive_risk (the narrowed
        // diagnostic now only fires for Lucene-emitted BM25 results, see T012).
        assertThat(response.diagnostics()).contains("retrieval.no_results");
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_false_positive_risk");
    }

    private Artifact artifact() {
        Evidence evidence = new Evidence("test", "src/LegacyReport.java", 10, 20,
                "legacy", "fixture", Confidence.HEURISTIC);
        return new Artifact("java.class:LegacyReport", "java.class", "legacy", "LegacyReport",
                "com.acme.LegacyReport", "summary", "report joins legacy table through dynamic SQL",
                "src/LegacyReport.java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
