package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * Feature 128 (T001 / FR-001, FR-002, FR-003): {@link SearchArtifactsTool#handle} resolves
 * a missing/null {@code projection} arg to {@link DetailLevel#STANDARD} (the new compact default).
 *
 * <p>Assertions:
 * <ul>
 *   <li>(a) No projection key → {@code lastProjection() == CONCISE}; toPayload output omits the
 *       three presentation keys and retains load-bearing fields.</li>
 *   <li>(b) Explicit {@code projection=full} → {@code lastProjection() == FULL}; presentation
 *       keys present.</li>
 *   <li>(c) Explicit {@code projection=concise} → {@code lastProjection() == CONCISE}.</li>
 *   <li>(d) Unknown projection → usage error ({@link IllegalArgumentException}).</li>
 *   <li>(e) {@code lastProjection} initial value is CONCISE (before any handle call).</li>
 * </ul>
 */
class SearchArtifactsToolDefaultProjectionTest {

    /** The three per-entry presentation fields that CONCISE omits. */
    private static final List<String> CONCISE_OMITTED_KEYS =
            List.of("matchedFields", "explanation", "matchedTokens");

    /**
     * Load-bearing fields always present regardless of kind/projection. 130: {@code artifactId}
     * (==id) and the flat {@code sourceLocation} string are dropped; {@code qualifiedName} is now
     * conditional (omitted when == id-suffix, Rule 2a) so it is no longer load-bearing.
     */
    private static final List<String> LOAD_BEARING_KEYS =
            List.of("id", "name", "rank", "score",
                    "matchPhase", "evidenceAvailable", "confidence",
                    "location");

    // (e) Initial value before any handle call is CONCISE
    @Test
    void lastProjectionInitialValueIsConciise() {
        // Feature 407: the shared "last parsed" field is gone; what a call naming no control gets is
        // RenderControls.DEFAULTS, built per call.
        assertThat(RenderControls.DEFAULTS.detailLevel())
                .as("lastProjection initial value must be CONCISE (FR-003)")
                .isEqualTo(DetailLevel.STANDARD);
    }

    // (a) No projection key → lastProjection() == CONCISE; compact payload
    @Test
    void noProjectionKeyResolvesToConcise() {
        CapturingService service = new CapturingService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order"));

        assertThat(service.lastControls.detailLevel())
                .as("missing projection must resolve to CONCISE")
                .isEqualTo(DetailLevel.STANDARD);
    }

    // (a) No projection key → toPayload output omits the three presentation keys
    @Test
    void noProjectionKeyYieldsCompactToPayloadOutput() {
        CapturingService service = new CapturingService(richResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of("query", "order"));
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, service.lastControls.detailLevel());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).isNotEmpty();
        Map<String, Object> entry = data.getFirst();

        // CONCISE OMITS these three keys (key-absent, not null)
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(entry)
                    .as("default (no-projection) output must omit '%s' (key-absent)", key)
                    .doesNotContainKey(key);
        }

        // All load-bearing keys must be present
        for (String key : LOAD_BEARING_KEYS) {
            assertThat(entry)
                    .as("default output must retain load-bearing field '%s'", key)
                    .containsKey(key);
        }
    }

    // (b) Explicit projection=full → lastProjection() == FULL; presentation keys present
    @Test
    void explicitFullProjectionReturnsFullPayload() {
        CapturingService service = new CapturingService(richResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of("query", "order", "detailLevel", "full"));

        assertThat(service.lastControls.detailLevel())
                .as("explicit full must be recorded as FULL")
                .isEqualTo(DetailLevel.FULL);

        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, service.lastControls.detailLevel());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).isNotEmpty();
        Map<String, Object> entry = data.getFirst();

        // All three presentation keys must be PRESENT in full
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(entry)
                    .as("explicit full must include '%s'", key)
                    .containsKey(key);
        }
    }

    // (c) Explicit projection=concise → lastProjection() == CONCISE
    @Test
    void explicitConciseProjectionRecordsConciise() {
        CapturingService service = new CapturingService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "detailLevel", "standard"));

        assertThat(service.lastControls.detailLevel())
                .as("explicit concise must be recorded as CONCISE")
                .isEqualTo(DetailLevel.STANDARD);
    }

    // (c-case-insensitive) projection=CONCISE (uppercase) → CONCISE
    @Test
    void explicitConciseProjectionCaseInsensitive() {
        CapturingService service = new CapturingService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "detailLevel", "STANDARD"));

        assertThat(service.lastControls.detailLevel()).isEqualTo(DetailLevel.STANDARD);
    }

    // (d) Unknown projection → IllegalArgumentException (usage error)
    @Test
    void unknownProjectionValueThrowsIllegalArgument() {
        CapturingService service = new CapturingService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        assertThatThrownBy(() -> tool.handle(Map.of("query", "order", "detailLevel", "verbose")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailLevel must be 'summary', 'standard', or 'full'");
    }

    // Null (explicit null value) behaves same as missing key → CONCISE
    @Test
    void nullProjectionValueResolvesToConcise() {
        CapturingService service = new CapturingService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        // null input map → uses empty map path → no projection key
        tool.handle(null);

        assertThat(service.lastControls.detailLevel()).isEqualTo(DetailLevel.STANDARD);
    }

    // projection_mode alias: no value → CONCISE
    @Test
    void projectionModeAliasAbsentResolvesToConcise() {
        CapturingService service = new CapturingService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        // neither projection nor projection_mode provided
        tool.handle(Map.of("query", "order", "maxResults", 1));

        assertThat(service.lastControls.detailLevel()).isEqualTo(DetailLevel.STANDARD);
    }

    // Feature 176 (FR-014): the projection_mode snake alias is no longer honored → CONCISE default.
    @Test
    void projectionModeAliasIsNoLongerHonored() {
        CapturingService service = new CapturingService(emptyResponse());
        SearchArtifactsTool tool = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "projection_mode", "full"));

        assertThat(service.lastControls.detailLevel()).isEqualTo(DetailLevel.STANDARD);
    }

    // Compact default does NOT change result ordering: id/rank/score lists are identical to full
    @Test
    void defaultConciseAndExplicitFullShareIdenticalOrderedIdsRanksScores() {
        AgentNavigationResponse<RankedResult> response = richResponse();
        CapturingService serviceA = new CapturingService(response);
        CapturingService serviceB = new CapturingService(response);

        SearchArtifactsTool toolA = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(serviceA));
        SearchArtifactsTool toolB = new SearchArtifactsTool(new io.effective.retrieval.mcp.McpRetrievalFacade(serviceB));

        AgentNavigationResponse<RankedResult> conciseResp = toolA.handle(Map.of("query", "order"));
        AgentNavigationResponse<RankedResult> fullResp = toolB.handle(Map.of("query", "order", "detailLevel", "full"));

        Map<String, Object> concisePayload = SearchArtifactsTool.toPayload(conciseResp, DetailLevel.STANDARD);
        Map<String, Object> fullPayload = SearchArtifactsTool.toPayload(fullResp, DetailLevel.FULL);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> conciseData = (List<Map<String, Object>>) concisePayload.get("data");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fullData = (List<Map<String, Object>>) fullPayload.get("data");

        assertThat(conciseData).hasSameSizeAs(fullData);
        for (int i = 0; i < conciseData.size(); i++) {
            assertThat(conciseData.get(i).get("id")).isEqualTo(fullData.get(i).get("id"));
            assertThat(conciseData.get(i).get("rank")).isEqualTo(fullData.get(i).get("rank"));
            assertThat(conciseData.get(i).get("score")).isEqualTo(fullData.get(i).get("score"));
        }
    }

    // ====== helpers ======

    private static RankedResult result(String id, int rank) {
        return new RankedResult(id, id, id, "com.example." + id,
                MatchPhase.EXACT, rank, 0.9 - rank * 0.01,
                List.of("qualifiedName"), "src/F.java:L1",
                true, "match explanation", Confidence.EXACT);
    }

    private static AgentNavigationResponse<RankedResult> emptyResponse() {
        return new AgentNavigationResponse<>("gen-default-1",
                List.of(), "0 result(s)", List.of(), false, 100,
                null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
    }

    private static AgentNavigationResponse<RankedResult> richResponse() {
        RankedResult r1 = result("java.class:OrderService", 1);
        RankedResult r2 = result("java.class:OrderDao", 2);
        return new AgentNavigationResponse<>("gen-default-2",
                List.of(r1, r2), "2 result(s)",
                List.of(r1.artifactId(), r2.artifactId()),
                false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r1, r2)));
    }

    // Minimal capturing service stub
    private static final class CapturingService
            extends io.effective.retrieval.core.runtime.service.RetrievalService {
        private final AgentNavigationResponse<RankedResult> response;
        // Feature 407: the controls handle() actually handed the service, replacing the tool's
        // removed lastDetailLevel() stash — what the service received is the stronger oracle.
        RetrievalControls lastControls;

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
            lastControls = controls;
            return response;
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls, String cursor, boolean invalidTestScope,
                boolean invalidMinConfidence, boolean invalidPhase) {
            lastControls = controls;
            return response;
        }
    }
}
