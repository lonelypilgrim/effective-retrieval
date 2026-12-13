package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import io.effective.retrieval.mcp.tools.TraceFromEntrypointTool;
import io.effective.retrieval.mcp.tools.TraceFromTableTool;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 389 (FR-006, contract C4): the search-surface page default moves ALONE. Every other MCP
 * tool that sizes its page from the shared record default still resolves 20 when {@code maxResults}
 * is omitted. Observed at the service seam — the controls the tool hands to the service — never as a
 * row count, because none of these tools can fill 20 rows on a fixture and a cardinality pin would
 * either false-red or be weakened to "non-empty".
 *
 * <p>The literal 20 is deliberate: it is the record default's value, and if that value ever moves it
 * moves deliberately, with this pin. The population itself (which tools read the shared default) is
 * pinned against source by {@link SharedPageDefaultReaderCensusTest}; this test pins the value at
 * each member.
 */
class SharedPageDefaultSiblingPinsTest {

    static final int RECORD_DEFAULT = 20;

    private static final class SeamCapturingService extends RetrievalService {
        RetrievalControls lastControls;

        @Override
        public ImpactResult impact(ImpactQuery query) {
            lastControls = query.controls();
            return new ImpactResult(query.artifactId(), List.of(), GenerationFreshnessState.CURRENT, null,
                    List.of());
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            lastControls = query.controls();
            return new FlowExplanationResult(query.entryArtifactId(), "gen-1",
                    GenerationFreshnessState.CURRENT, "flow", List.of(), null, List.of());
        }

        // Feature 524: the MCP tools call the servedBytes overloads, so the seam is captured there.
        @Override
        public EntrypointTraceResult traceFromEntrypoint(String entrypoint, String method,
                RetrievalControls controls, String cursor,
                java.util.function.ToIntFunction<? super EntrypointTraceResult> servedBytes) {
            lastControls = controls;
            return TraceToolTestSupport.entrypointResult();
        }

        @Override
        public TableTraceResult traceFromTable(String tableName, RetrievalControls controls, String cursor,
                java.util.function.ToIntFunction<? super TableTraceResult> servedBytes) {
            lastControls = controls;
            return TraceToolTestSupport.tableResult();
        }
    }

    @Test
    void theRecordDefaultItselfIsTwenty() {
        assertThat(RetrievalControls.defaults().maxResults()).isEqualTo(RECORD_DEFAULT);
    }

    @Test
    void impactResolvesTheRecordDefaultWhenMaxResultsIsOmitted() {
        SeamCapturingService service = new SeamCapturingService();
        new ImpactTool(new McpRetrievalFacade(service)).handle(Map.of("artifactId", "java.class:X"));
        assertThat(service.lastControls.maxResults()).isEqualTo(RECORD_DEFAULT);
    }

    @Test
    void explainRelatedForwardFlowResolvesTheRecordDefaultWhenMaxResultsIsOmitted() {
        SeamCapturingService service = new SeamCapturingService();
        new ExplainRelatedTool(new McpRetrievalFacade(service)).handle(Map.of("from", "java.class:X"));
        assertThat(service.lastControls.maxResults()).isEqualTo(RECORD_DEFAULT);
    }

    @Test
    void traceFromEntrypointResolvesTheRecordDefaultWhenMaxResultsIsOmitted() {
        SeamCapturingService service = new SeamCapturingService();
        new TraceFromEntrypointTool(new McpRetrievalFacade(service)).handle(Map.of("entrypoint", "/users/{id}"));
        assertThat(service.lastControls.maxResults()).isEqualTo(RECORD_DEFAULT);
    }

    @Test
    void traceFromTableResolvesTheRecordDefaultWhenMaxResultsIsOmitted() {
        SeamCapturingService service = new SeamCapturingService();
        new TraceFromTableTool(new McpRetrievalFacade(service)).handle(Map.of("tableName", "ORDERS"));
        assertThat(service.lastControls.maxResults()).isEqualTo(RECORD_DEFAULT);
    }
}
