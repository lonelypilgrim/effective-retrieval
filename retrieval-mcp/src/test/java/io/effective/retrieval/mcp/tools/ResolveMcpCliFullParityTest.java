package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T044) — MCP↔CLI byte parity across outcome variants and boundary inputs. */
class ResolveMcpCliFullParityTest {

    @TempDir
    Path projectRoot;

    @Test
    void noneOutcomeBytesMatch() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        assertParity(service, Map.of("name", "Missing"));
    }

    @Test
    void candidatesOutcomeBytesMatch() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaMethod("java.method:a#m", "m", "a#m", "a"),
                ResolveSymbolMcpTestSupport.javaMethod("java.method:b#m", "m", "b#m", "b")));
        assertParity(service, Map.of("name", "m", "limit", 1));
    }

    @Test
    void uniqueOutcomeBytesMatch() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        assertParity(service, Map.of("name", "A"));
    }

    @Test
    void invalidKindAndLimitClampParity() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        assertParity(service, Map.of("name", "A", "kind", "ghost.kind", "limit", 0));
    }

    @Test
    void generationIdPresentInPayload() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        ResolveSymbolTool.Parsed parsed = ResolveSymbolTool.parse(Map.of("name", "A"));
        String json = ResponseJson.toJson(ResolveSymbolTool.toPayload(
                new McpRetrievalFacade(service).resolveSymbol(parsed.request())));
        assertThat(json).contains("generationId");
    }

    @Test
    void blankNameRejectEnvelopeIsStable() {
        Map<String, Object> reject = ResolveSymbolTool.parse(Map.of("name", " ")).reject();
        assertThat(reject.get("error")).isEqualTo("invalid_parameters");
        assertThat(reject.get("code")).isEqualTo(ResolveDiagnosticCodes.BLANK_NAME);
        String json = ResponseJson.toJson(reject);
        assertThat(json).contains(ResolveDiagnosticCodes.BLANK_NAME);
    }

    @Test
    void defaultLimitParityForMultiCandidateQuery() {
        var methods = new java.util.ArrayList<io.effective.retrieval.core.api.model.Artifact>();
        for (int i = 0; i < 12; i++) {
            methods.add(ResolveSymbolMcpTestSupport.javaMethod(
                    "java.method:n" + i + "#m", "m", "n" + i + "#m", "n" + i));
        }
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, methods);
        assertParity(service, Map.of("name", "m"));
    }

    @Test
    void overCeilingLimitParity() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        assertParity(service, Map.of("name", "A", "limit", 200));
    }

    private static void assertParity(RetrievalService service, Map<String, Object> input) {
        ResolveSymbolTool.Parsed parsed = ResolveSymbolTool.parse(input);
        if (parsed.reject() != null) {
            assertThat(parsed.reject().get("error")).isEqualTo("invalid_parameters");
            assertThat(parsed.reject().get("tool")).isEqualTo("resolve_symbol");
            return;
        }
        var direct = service.resolveSymbol(parsed.request());
        var facade = new McpRetrievalFacade(service).resolveSymbol(parsed.request());
        String directJson = ResponseJson.toJson(ResolveSymbolTool.toPayload(direct));
        String facadeJson = ResponseJson.toJson(ResolveSymbolTool.toPayload(facade));
        assertThat(facadeJson).isEqualTo(directJson);
    }
}
