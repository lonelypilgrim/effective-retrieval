package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import io.effective.retrieval.mcp.tools.RecommendTestsTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T032 / FR-013/G2-H4) — {@code packingEvidence} is a TRUNCATION-CONDITIONAL field and MUST NOT
 * join the stable {@code sharedFields} surface. A non-truncating {@code get_test_coverage}/{@code recommend_tests}
 * payload does NOT carry {@code packingEvidence} (so it is not part of the stable field set the
 * {@code ContractMcpCliSurfaceSnapshotTest} pins), and {@code assemble_fix_context} is not in that surface at
 * all. This guards that the conditional field never silently enters a sharedFields literal.
 */
class PackingEvidenceSurfaceUnchangedTest {

    @Test
    void nonTruncatingCoveragePayloadHasNoPackingEvidence() {
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK, "java.method:a.S#m()",
                "java.method", "covered_by", List.of(), new TestCoverageView.Notes(0, 0, 0, 0), false, 0, null);
        Map<String, Object> payload = GetTestCoverageTool.toPayload(view);
        assertThat(payload).doesNotContainKey("packingEvidence");
    }

    @Test
    void nonTruncatingRecommendTestsPayloadHasNoPackingEvidence() {
        RecommendTestsResult result = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of(), List.of(), List.of(), List.of(), Map.of(), 0, Map.of(), false, 0, false, 0, null,
                RecommendTestsResult.CAVEAT, "g", "g");
        Map<String, Object> payload = RecommendTestsTool.toPayload(result);
        assertThat(payload).doesNotContainKey("packingEvidence");
    }
}
