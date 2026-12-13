package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 524 (FR-009) — the trace reads the complete walk through a mode {@code explainFlow} never uses. Called
 * directly, {@code explainFlow} still pages its walk: 20 steps, a continuation, and {@code flow.response_truncated}
 * with the accepted count.
 */
class ExplainFlowUnchangedTest {

    @TempDir
    Path projectRoot;

    @Test
    void explainFlowStillServesOnePageOfTheWideWalk() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.wideHandler());
        RetrievalControls d = RetrievalControls.defaults();
        RetrievalControls callsOnly = new RetrievalControls(d.minScore(), d.maxResults(), d.maxResponseSize(),
                d.maxHops(), d.maxDepth(), d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of("calls"),
                Set.of());

        FlowExplanationResult flow = service.explainFlow(
                new FlowExplanationQuery("java.method:WideController.get", callsOnly, null));

        assertThat(flow.steps()).hasSize(20);
        assertThat(flow.steps()).extracting(FlowStep::artifactId).doesNotContain(TraceFixtures.wideMethod(27));
        assertThat(flow.continuation()).isNotNull();
        Diagnostic truncated = flow.diagnostics().stream()
                .filter(x -> FlowDiagnosticCodes.RESPONSE_TRUNCATED.equals(x.code())).findFirst().orElseThrow();
        assertThat(truncated.details()).containsEntry("nextOffset", 20).containsEntry("acceptedCount", 27);
    }
}
