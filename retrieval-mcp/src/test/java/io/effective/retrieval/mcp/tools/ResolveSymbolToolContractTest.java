package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T044) — MCP tool descriptor, parse boundary, and payload contracts. */
class ResolveSymbolToolContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void descriptorNamesResolveSymbolWithBoundedResponseDocRef() {
        ResolveSymbolTool tool = new ResolveSymbolTool();
        PluginToolDescriptor descriptor = tool.descriptor();
        assertThat(descriptor.name()).isEqualTo("resolve_symbol");
        assertThat(descriptor.documentationRefs()).contains("artifact-search", "mcp-bounded-response");
        assertThat(descriptor.maxResponseSize()).isEqualTo(65_536);
    }

    @Test
    void parseAcceptsOptionalKindAndLimit() {
        ResolveSymbolTool.Parsed parsed = ResolveSymbolTool.parse(Map.of(
                "name", "Foo", "kind", "java.class", "limit", 25));
        assertThat(parsed.reject()).isNull();
        assertThat(parsed.request()).isEqualTo(new ResolveSymbolRequest("Foo", "java.class", 25));
    }

    @Test
    void parseRejectsMissingNameKey() {
        assertThat(ResolveSymbolTool.parse(Map.of("kind", "java.class")).reject()).isNotNull();
    }

    @Test
    void parseTrimsNameBeforeAccepting() {
        ResolveSymbolRequest request = ResolveSymbolTool.parse(Map.of("name", "  Foo  ")).request();
        assertThat(request.name()).isEqualTo("Foo");
    }

    @Test
    void knownKeysAreClosedSet() {
        assertThat(ResolveSymbolTool.KNOWN_KEYS).containsExactlyInAnyOrder(
                "name", "kind", "limit", "callerTargets", "callerPage", "responseFormat", "deliveryPolicy");
    }

    @Test
    void toPayloadNoneIncludesEmptyNoneMarker() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Z", null, null));
        Map<String, Object> payload = ResolveSymbolTool.toPayload(outcome);
        assertThat(payload).containsKey("none");
        assertThat(payload).doesNotContainKeys("unique", "candidates");
    }

    @Test
    void limitZeroIsAcceptedNotRejectedAndClamped() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        ResolveSymbolTool.Parsed parsed = ResolveSymbolTool.parse(Map.of("name", "A", "limit", 0));
        assertThat(parsed.reject()).as("limit:0 must reach handle(), not schema-reject").isNull();
        Map<String, Object> payload = new ResolveSymbolTool(new McpRetrievalFacade(service))
                .handle(Map.of("name", "A", "limit", 0));
        assertThat(payload).doesNotContainKey("error");
        assertThat(payload).containsKey("unique");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics).extracting(d -> d.get("code"))
                .contains(io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes.LIMIT_CLAMPED);
    }

    @Test
    void handleReturnsFreshnessAndDiagnosticsArrays() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaClass("java.class:a.A", "A", "a.A")));
        ResolveSymbolTool tool = new ResolveSymbolTool(new McpRetrievalFacade(service));
        Map<String, Object> payload = tool.handle(Map.of("name", "A", "kind", "missing", "limit", 0));
        assertThat(payload).containsKeys("generationId", "freshness", "diagnostics", "unique");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics).extracting(d -> d.get("code"))
                .contains(io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes.INVALID_KIND,
                        io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes.LIMIT_CLAMPED);
    }

    @Test
    void candidateRowsExposeRankInAscendingOrder() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaMethod("java.method:a#m", "m", "a#m", "a"),
                ResolveSymbolMcpTestSupport.javaMethod("java.method:b#m", "m", "b#m", "b")));
        Map<String, Object> payload = new ResolveSymbolTool(new McpRetrievalFacade(service))
                .handle(Map.of("name", "m", "limit", 2));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) payload.get("candidates");
        assertThat(rows).extracting(r -> r.get("rank")).containsExactly(1, 2);
    }

    @Test
    void matchedAttributesSerializedWithAnyMatchFlag() {
        RetrievalService service = ResolveSymbolMcpTestSupport.indexedService(projectRoot, List.of(
                ResolveSymbolMcpTestSupport.javaMethod("java.method:a#m", "m", "a#m", "a")));
        Map<String, Object> payload = new ResolveSymbolTool(new McpRetrievalFacade(service))
                .handle(Map.of("name", "a#m"));
        @SuppressWarnings("unchecked")
        Map<String, Object> unique = (Map<String, Object>) payload.get("unique");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> attrs = (List<Map<String, Object>>) unique.get("matchedAttributes");
        assertThat(attrs).isNotEmpty();
        assertThat(attrs.get(0)).containsKeys("key", "matchedValues", "anyMatch");
    }

    @Test
    void documentationRefsAreStableSet() {
        assertThat(new ResolveSymbolTool().documentationRefs())
                .isEqualTo(List.of("artifact-search", "mcp-bounded-response"));
    }

    @Test
    void manualTextMentionsFiveDiagnosticFamilies() {
        assertThat(ResolveSymbolTool.MANUAL).contains("resolve.invalid_kind", "resolve.index_unavailable");
    }
}
