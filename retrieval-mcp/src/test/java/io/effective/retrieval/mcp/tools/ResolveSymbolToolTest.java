package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T031) — MCP handle + toPayload contract. */
class ResolveSymbolToolTest {

    @TempDir
    Path projectRoot;

    @Test
    void uniquePayloadCarriesEvidenceFields() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        ResolveSymbolTool tool = new ResolveSymbolTool(new McpRetrievalFacade(service));
        Map<String, Object> payload = tool.handle(Map.of("name", "A"));
        assertThat(payload).containsKey("unique");
        @SuppressWarnings("unchecked")
        Map<String, Object> unique = (Map<String, Object>) payload.get("unique");
        assertThat(unique).containsKeys("artifactId", "kind", "confidence", "matchedAttributes", "sourceLocation", "rank");
        assertThat(unique.get("confidence")).isEqualTo("EXACT");
    }

    @Test
    void candidatesPayloadIncludesOmittedMetadata() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaMethod("java.method:a#m", "m", "a#m", "a"),
                ResolveSymbolMcpTestSupport.javaMethod("java.method:b#m", "m", "b#m", "b")));
        ResolveSymbolTool tool = new ResolveSymbolTool(new McpRetrievalFacade(service));
        Map<String, Object> payload = tool.handle(Map.of("name", "m", "limit", 1));
        assertThat(payload).containsKeys("candidates", "omittedCount", "truncated");
        assertThat(payload.get("truncated")).isEqualTo(true);
    }

    @Test
    void nonNumericLimitClampsWithoutThrowing() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        ResolveSymbolTool tool = new ResolveSymbolTool(new McpRetrievalFacade(service));
        Map<String, Object> payload = tool.handle(Map.of("name", "A", "limit", "abc"));
        assertThat(payload).containsKey("unique");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics).extracting(d -> d.get("code"))
                .contains(ResolveDiagnosticCodes.LIMIT_CLAMPED);
    }

    @Test
    void blankNameIsRejectEnvelope() {
        ResolveSymbolTool tool = new ResolveSymbolTool(new McpRetrievalFacade(
                ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of())));
        Map<String, Object> payload = tool.handle(Map.of("name", "  "));
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo(ResolveDiagnosticCodes.BLANK_NAME);
    }
}
