package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T035, FR-019, SC-007) — resolve_symbol does not alter search_artifacts semantics. */
class ResolveSymbolNonInterferenceTest {

    @TempDir
    Path projectRoot;

    @Test
    void searchArtifactsPayloadIsByteIdenticalBeforeAndAfterResolve() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        RetrievalControls controls =
                new RetrievalControls(0.0, 10, 32768, 8, 8, 200, true, Set.of(), Set.of());
        AgentNavigationResponse<RankedResult> beforeSearch =
                service.searchArtifactsForAgent("A", "java.class", null, controls, null);
        String before = ResponseJson.toJson(SearchArtifactsTool.toPayload(beforeSearch, DetailLevel.STANDARD));

        new ResolveSymbolTool(new McpRetrievalFacade(service)).handle(Map.of("name", "A"));

        AgentNavigationResponse<RankedResult> afterSearch =
                service.searchArtifactsForAgent("A", "java.class", null, controls, null);
        String after = ResponseJson.toJson(SearchArtifactsTool.toPayload(afterSearch, DetailLevel.STANDARD));

        assertThat(after).isEqualTo(before);
    }
}
