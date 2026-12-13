package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 053 D7 / FR-005..FR-009: pins MCP responseFormat dispatch through the
 * registered gateway. Default JSON keeps the existing envelope shape;
 * markdown / plain emit the {rendered, responseFormat} envelope; snake
 * and camel aliases are accepted; unknown values silently fall back.
 */
class McpResponseFormatDispatchTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void searchArtifactsJsonDefaultPreservesStructuredEnvelope() {
        Object result = invokeSearch(Map.of("query", "Order", "kind", "java.class", "module", "orders"));
        assertThat(result).isNotNull();
        // No "rendered" key in JSON-mode output; the AgentNavigationResponse is the result.
        assertThat(JSON.valueToTree(result).has("rendered")).isFalse();
    }

    @Test
    void searchArtifactsMarkdownReturnsRenderedEnvelopeWithOnlyTwoKeys() {
        Object result = invokeSearch(Map.of("query", "Order", "kind", "java.class",
                "module", "orders", "responseFormat", "markdown"));

        @SuppressWarnings("unchecked")
        Map<String, Object> envelope = (Map<String, Object>) result;
        assertThat(envelope).containsOnlyKeys("rendered", "responseFormat");
        assertThat(envelope).containsEntry("responseFormat", "markdown");
        assertThat(envelope.get("rendered").toString()).contains("# search").contains("🟢");
    }

    @Test
    void searchArtifactsPlainEnvelopeOmitsEmojiAndUsesAsciiBands() {
        // Feature 176: canonical camelCase responseFormat + kindFilter/moduleFilter (snake/aliases removed).
        Object result = invokeSearch(Map.of("query", "Order", "kindFilter", "java.class",
                "moduleFilter", "orders", "responseFormat", "plain"));

        @SuppressWarnings("unchecked")
        Map<String, Object> envelope = (Map<String, Object>) result;
        assertThat(envelope).containsEntry("responseFormat", "plain");
        String rendered = envelope.get("rendered").toString();
        assertThat(rendered).contains("[HIGH]").doesNotContain("🟢");
    }

    @Test
    void searchArtifactsUnknownFormatSilentlyFallsBackToJson() {
        Object result = invokeSearch(Map.of("query", "Order", "kindFilter", "java.class",
                "moduleFilter", "orders", "responseFormat", "yaml"));

        // Silent fallback: structured envelope returned, no "rendered" wrapper.
        assertThat(JSON.valueToTree(result).has("rendered")).isFalse();
    }

    @Test
    void responseFormatKeyDoesNotEchoIntoJsonModePayload() {
        // FR-006: responseFormat MUST NOT be forwarded to handler nor appear
        // in the JSON-mode response payload. Verify by comparing the raw JSON
        // shape with and without the explicit responseFormat=json key.
        Object withFlag = invokeSearch(Map.of("query", "Order", "kind", "java.class",
                "module", "orders", "responseFormat", "json"));
        Object withoutFlag = invokeSearch(Map.of("query", "Order", "kind", "java.class",
                "module", "orders"));

        // 083 (Gate-2 C1): FULL search JSON no longer carries responseSizeBytes (the shared toPayload builder
        // emits only pageInfo.byteEstimate), so the two structured envelopes compare directly.
        JsonNode a = JSON.valueToTree(withFlag);
        JsonNode b = JSON.valueToTree(withoutFlag);
        assertThat(a.has("responseSizeBytes")).isFalse();
        assertThat(b.has("responseSizeBytes")).isFalse();
        assertThat(a.get("data").toString()).isEqualTo(b.get("data").toString());
        assertThat(a.get("generationId")).isEqualTo(b.get("generationId"));
        // Neither node should carry the responseFormat input key as an output field.
        assertThat(a.has("responseFormat")).isFalse();
        assertThat(b.has("responseFormat")).isFalse();
    }

    @Test
    void getArtifactMarkdownReturnsTwoKeyRenderedEnvelope() {
        McpToolGateway gateway = gatewayWithIndexedFixture();
        Object result = gateway.invoke("get_artifact", Map.of(
                "artifactId", "java.class:com.example.OrderService",
                "responseFormat", "markdown"));

        @SuppressWarnings("unchecked")
        Map<String, Object> envelope = (Map<String, Object>) result;
        assertThat(envelope).containsOnlyKeys("rendered", "responseFormat");
        assertThat(envelope).containsEntry("responseFormat", "markdown");
        assertThat(envelope.get("rendered").toString()).contains("# get_artifact");
    }

    @Test
    void traverseMarkdownReturnsTwoKeyRenderedEnvelope() {
        // Feature 176: trace_path absorbed into traverse; canonical camelCase fromArtifactId/toArtifactId.
        McpToolGateway gateway = gatewayWithIndexedFixture();
        Object result = gateway.invoke("traverse", Map.of(
                "fromArtifactId", "java.class:com.example.OrderService",
                "toArtifactId", "java.class:com.example.OrderService",
                "responseFormat", "plain"));

        @SuppressWarnings("unchecked")
        Map<String, Object> envelope = (Map<String, Object>) result;
        assertThat(envelope).containsOnlyKeys("rendered", "responseFormat");
        assertThat(envelope).containsEntry("responseFormat", "plain");
        assertThat(envelope.get("rendered").toString()).contains("traverse");
    }

    private Object invokeSearch(Map<String, Object> input) {
        McpToolGateway gateway = gatewayWithIndexedFixture();
        return gateway.invoke("search_artifacts", input);
    }

    private McpToolGateway gatewayWithIndexedFixture() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Evidence ev = new Evidence("dispatch-test", "src/OrderService.java", 1, 5,
                "OrderService", "fixture", Confidence.EXACT);
        Artifact orderService = new Artifact("java.class:com.example.OrderService",
                "java.class", "orders", "OrderService", "com.example.OrderService",
                "summary", "OrderService text body",
                "src/OrderService.java:L1-L5", Map.of(), "dispatch-test", "g1", List.of(ev));
        lucene.index(List.of(orderService), "g1");
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        return invokeGatewayFactory(new McpRetrievalFacade(service));
    }

    private static McpToolGateway invokeGatewayFactory(McpRetrievalFacade facade) {
        try {
            var m = McpServerMain.class.getDeclaredMethod("gateway", McpRetrievalFacade.class);
            m.setAccessible(true);
            return (McpToolGateway) m.invoke(null, facade);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
