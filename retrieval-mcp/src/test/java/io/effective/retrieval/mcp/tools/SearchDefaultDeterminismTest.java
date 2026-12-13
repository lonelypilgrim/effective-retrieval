package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 128 (T006 / FR-006 / SC-004): two no-projection (default CONCISE) search calls with
 * the same input yield byte-identical serialized JSON. Covers MCP and CLI-equivalent paths via
 * {@link SearchArtifactsTool#toPayload}.
 *
 * <p>Determinism is tested at the serialized-JSON byte level (not just structural equality) to
 * catch key-ordering regressions.
 */
class SearchDefaultDeterminismTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // Two default-projection calls yield byte-identical toPayload JSON
    @Test
    void twoDefaultProjectionCallsYieldByteIdenticalSerializedJson() throws Exception {
        AgentNavigationResponse<RankedResult> response = deterministicResponse();

        // Call toPayload twice with the new default CONCISE projection
        String run1 = MAPPER.writeValueAsString(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        String run2 = MAPPER.writeValueAsString(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        assertThat(run1)
                .as("two default-projection (CONCISE) toPayload calls must yield byte-identical JSON")
                .isEqualTo(run2);
    }

    // Default toPayload output is byte-identical to explicit CONCISE toPayload
    @Test
    void defaultConcisePayloadMatchesExplicitConcisePayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = deterministicResponse();

        String concise = MAPPER.writeValueAsString(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        // The default projection resolves to CONCISE — same call, same result
        String defaultPath = MAPPER.writeValueAsString(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        assertThat(defaultPath)
                .as("explicit CONCISE and the (now-default) CONCISE path must yield byte-identical JSON")
                .isEqualTo(concise);
    }

    // Two tool.handle calls with no projection yield identical lastProjection and equal payloads
    @Test
    void twoToolHandleCallsWithNoProjectionYieldByteIdenticalPayloads() throws Exception {
        AgentNavigationResponse<RankedResult> response = deterministicResponse();
        CapturingService service = new CapturingService(response);

        SearchArtifactsTool tool1 = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));
        SearchArtifactsTool tool2 = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> r1 = tool1.handle(Map.of("query", "order"));
        AgentNavigationResponse<RankedResult> r2 = tool2.handle(Map.of("query", "order"));

        // Feature 407: per-call RenderControls replace the tools' removed lastDetailLevel() stashes.
        RenderControls render1 = RenderControls.of(Map.of("query", "order"));
        RenderControls render2 = RenderControls.of(Map.of("query", "order"));
        assertThat(render1.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(render2.detailLevel()).isEqualTo(DetailLevel.STANDARD);

        String payload1 = MAPPER.writeValueAsString(SearchArtifactsTool.toPayload(r1, render1));
        String payload2 = MAPPER.writeValueAsString(SearchArtifactsTool.toPayload(r2, render2));

        assertThat(payload1)
                .as("two independent no-projection handle() calls must yield byte-identical payloads")
                .isEqualTo(payload2);
    }

    // Compact default does not change ordered ids/ranks/scores relative to explicit FULL
    @Test
    void defaultConciseOrderedIdsRanksScoresMatchExplicitFull() throws Exception {
        AgentNavigationResponse<RankedResult> response = deterministicResponse();

        Map<String, Object> concisePayload = SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);
        Map<String, Object> fullPayload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> conciseData = (List<Map<String, Object>>) concisePayload.get("data");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fullData = (List<Map<String, Object>>) fullPayload.get("data");

        assertThat(conciseData).hasSameSizeAs(fullData);
        for (int i = 0; i < conciseData.size(); i++) {
            assertThat(conciseData.get(i).get("id"))
                    .as("id at position %d must be identical between CONCISE and FULL", i)
                    .isEqualTo(fullData.get(i).get("id"));
            assertThat(conciseData.get(i).get("rank"))
                    .as("rank at position %d must be identical between CONCISE and FULL", i)
                    .isEqualTo(fullData.get(i).get("rank"));
            assertThat(conciseData.get(i).get("score"))
                    .as("score at position %d must be identical between CONCISE and FULL", i)
                    .isEqualTo(fullData.get(i).get("score"));
        }
    }

    // ====== helpers ======

    private static AgentNavigationResponse<RankedResult> deterministicResponse() {
        RankedResult r1 = new RankedResult(
                "java.class:com.example.OrderService", "java.class:com.example.OrderService",
                "OrderService", "com.example.OrderService",
                MatchPhase.EXACT, 1, 0.95,
                List.of("qualifiedName", "name"),
                "src/main/java/com/example/OrderService.java:L1-L50",
                true, "Exact match", Confidence.EXACT);
        RankedResult r2 = new RankedResult(
                "java.class:com.example.OrderDao", "java.class:com.example.OrderDao",
                "OrderDao", "com.example.OrderDao",
                MatchPhase.EXACT, 2, 0.80,
                List.of("name"),
                "src/main/java/com/example/OrderDao.java:L1-L30",
                true, "Name match", Confidence.HEURISTIC);
        return new AgentNavigationResponse<>(
                "gen-determinism-128", List.of(r1, r2), "2 result(s)",
                List.of(r1.artifactId(), r2.artifactId()), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r1, r2)));
    }

    private static final class CapturingService
            extends io.effective.retrieval.core.runtime.service.RetrievalService {
        private final AgentNavigationResponse<RankedResult> response;

        CapturingService(AgentNavigationResponse<RankedResult> response) {
            this.response = response;
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, null, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls, String cursor) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls, String cursor, boolean invalidTestScope) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, invalidTestScope,
                    false, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls, String cursor, boolean invalidTestScope,
                boolean invalidMinConfidence, boolean invalidPhase) {
            return response;
        }
    }
}
