package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.mcp.tools.TraceFromEntrypointTool;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T036) — the trace_from_entrypoint tool advertises its schema, parses inputs
 * (entrypoint/method/cursor/maxDepth/maxResults), and renders the read-model into the schema's payload.
 */
class TraceFromEntrypointToolContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void descriptorExposesBoundedTraceContract() {
        TraceFromEntrypointTool tool = new TraceFromEntrypointTool(
                new McpRetrievalFacade(new CapturingService()));
        var descriptor = tool.descriptor();
        assertThat(tool.name()).isEqualTo("trace_from_entrypoint");
        assertThat(descriptor.name()).isEqualTo("trace_from_entrypoint");
        assertThat(descriptor.maxResponseSize()).isEqualTo(65536);
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void parsesInputsAndForwardsToTheService() {
        CapturingService service = new CapturingService();
        TraceFromEntrypointTool tool = new TraceFromEntrypointTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("entrypoint", "/users/{id}", "method", "GET", "maxDepth", 3, "maxResults", "5",
                "cursor", "cursor-1"));

        assertThat(service.lastEntrypoint).isEqualTo("/users/{id}");
        assertThat(service.lastMethod).isEqualTo("GET");
        assertThat(service.lastControls.maxDepth()).isEqualTo(3);
        assertThat(service.lastControls.maxResults()).isEqualTo(5);
        assertThat(service.lastCursor).isEqualTo("cursor-1");
        // Feature 524 (FR-004): the MCP tool fits each page on its served JSON bytes, measured exactly as served.
        EntrypointTraceResult sample = TraceToolTestSupport.entrypointResult();
        assertThat(service.lastServedBytes.applyAsInt(sample)).isEqualTo(io.effective.retrieval.core.runtime.output
                .ResponseJson.toJson(TraceFromEntrypointTool.toPayload(sample))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    void payloadRendersAllSchemaSectionsAndPerHopEvidence() throws Exception {
        EntrypointTraceResult result = TraceToolTestSupport.entrypointResult();
        Map<String, Object> payload = TraceFromEntrypointTool.toPayload(result);

        assertThat(payload).containsKeys("subject", "candidates", "downstreamCalls", "tables", "tests",
                "freshnessState", "diagnostics", "responseConfidence");
        String json = JSON.writeValueAsString(payload);
        assertThat(json).contains("\"spring.endpoint.handled_by\"", "\"specificityRank\":1",
                "\"confidence\":\"EXACT\"", "\"producer\":\"spring-mvc\"",
                "\"entrypoint.no_persistence_hop\"");
        // tables honest-empty -> serialized as an empty array.
        assertThat(json).contains("\"tables\":[]");
    }

    private static final class CapturingService extends RetrievalService {
        private String lastEntrypoint;
        private String lastMethod;
        private RetrievalControls lastControls;
        private String lastCursor;

        private java.util.function.ToIntFunction<? super EntrypointTraceResult> lastServedBytes;

        @Override
        public EntrypointTraceResult traceFromEntrypoint(String entrypoint, String method,
                RetrievalControls controls, String cursor,
                java.util.function.ToIntFunction<? super EntrypointTraceResult> servedBytes) {
            this.lastServedBytes = servedBytes;
            this.lastEntrypoint = entrypoint;
            this.lastMethod = method;
            this.lastControls = controls;
            this.lastCursor = cursor;
            return TraceToolTestSupport.entrypointResult();
        }
    }
}
