package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T033, SC-004) — MCP↔CLI byte parity. */
class ResolveMcpCliParityTest {

    @TempDir
    Path projectRoot;

    @Test
    void uniqueRequestBytesMatch() {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        assertParity(service, Map.of("name", "A"));
    }

    @Test
    void diagnosticsParityForInvalidKindAndLimitClamp() {
        RetrievalService service = ResolveCliTestSupport.indexedService(projectRoot, List.of(
                ResolveCliTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        assertParity(service, Map.of("name", "A", "kind", "missing.kind", "limit", 0));
    }

    private static void assertParity(RetrievalService service, Map<String, Object> input) {
        ResolveSymbolTool.Parsed parsed = ResolveSymbolTool.parse(input);
        var outcome = service.resolveSymbol(parsed.request());
        String mcp = ResponseJson.toJson(ResolveSymbolTool.toPayload(outcome));
        String cli = ResponseJson.toJson(ResolveSymbolTool.toPayload(
                new McpRetrievalFacade(service).resolveSymbol(parsed.request())));
        assertThat(cli).isEqualTo(mcp);
    }
}
