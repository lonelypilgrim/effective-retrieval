package io.effective.retrieval.core.runtime.recommendtests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (caveat) — the {@code RecommendTestsResult} carries the recall-lower-bound caveat
 * additively (FR-015) while the mandatory {@code CAVEAT} string stays byte-unchanged. The record's
 * defaulting constructors keep {@code recallDiagnostics} empty for pre-feature callers.
 */
class RecommendTestsRecallCaveatTest {

    @Test
    void recallDiagnosticsDefaultEmptyAndCaveatStringIsByteUnchanged() {
        RecommendTestsResult result = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("java.class:com.x.Foo"), List.of(), List.of(), List.of(), java.util.Map.of(), 0,
                java.util.Map.of(), false, 0, false, 0, null, RecommendTestsResult.CAVEAT, "a", "g");

        assertThat(result.recallDiagnostics()).isEmpty();
        assertThat(result.caveat()).isEqualTo(RecommendTestsResult.CAVEAT);
        assertThat(result.caveat()).contains("NEVER that no test");
    }

    @Test
    void withRecallDiagnosticsAttachesAdditivelyAndPreservesCaveatString() {
        Diagnostic caveat = new Diagnostic(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND,
                io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN, "recall lower bound",
                List.of("java.class:com.x.Foo"), null, List.of(), "search the test tree", "g", "core-runtime");
        RecommendTestsResult base = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("java.class:com.x.Foo"), List.of(), List.of(), List.of(), java.util.Map.of(), 0,
                java.util.Map.of(), false, 0, false, 0, null, RecommendTestsResult.CAVEAT, "a", "g");

        RecommendTestsResult withRecall = base.withRecallDiagnostics(List.of(caveat));

        assertThat(withRecall.recallDiagnostics()).singleElement().satisfies(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
        // The mandatory enumeration caveat string is untouched (FR-015).
        assertThat(withRecall.caveat()).isEqualTo(RecommendTestsResult.CAVEAT);
        // All other fields preserved.
        assertThat(withRecall.changeSet()).isEqualTo(base.changeSet());
        assertThat(withRecall.status()).isEqualTo(base.status());
    }
}
