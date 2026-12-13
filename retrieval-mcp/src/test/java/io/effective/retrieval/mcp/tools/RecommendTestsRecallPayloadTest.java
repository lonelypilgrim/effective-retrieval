package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (caveat) — the {@code recommend_tests} MCP payload surfaces the additive
 * {@code recallDiagnostics} (rendered via the shared DiagnosticCompactor) ONLY when the recall caveat fires,
 * and never disturbs the byte-unchanged {@code caveat} string.
 */
class RecommendTestsRecallPayloadTest {

    @Test
    void recallDiagnosticsAbsentWhenNoneFire() {
        RecommendTestsResult result = okResult().withRecallDiagnostics(List.of());

        Map<String, Object> payload = RecommendTestsTool.toPayload(result);

        assertThat(payload).doesNotContainKey("recallDiagnostics");
        assertThat(payload.get("caveat")).isEqualTo(RecommendTestsResult.CAVEAT);
    }

    @Test
    void recallDiagnosticsRenderedWhenPresent() {
        Diagnostic caveat = new Diagnostic(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND,
                DiagnosticSeverity.WARN, "recall lower bound", List.of("java.class:com.x.Foo"), null,
                List.of(), "search the test tree", "g", "core-runtime");
        RecommendTestsResult result = okResult().withRecallDiagnostics(List.of(caveat));

        Map<String, Object> payload = RecommendTestsTool.toPayload(result);

        assertThat(payload).containsKey("recallDiagnostics");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recall = (List<Map<String, Object>>) payload.get("recallDiagnostics");
        assertThat(recall).isNotEmpty();
        assertThat(recall.get(0).get("code"))
                .isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND);
        // The enumeration caveat string is untouched.
        assertThat(payload.get("caveat")).isEqualTo(RecommendTestsResult.CAVEAT);
    }

    private static RecommendTestsResult okResult() {
        return new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("java.class:com.x.Foo"), List.of(), List.of(), List.of(), Map.of(), 0, Map.of(),
                false, 0, false, 0, null, RecommendTestsResult.CAVEAT, "gen-a", "gen-g");
    }
}
