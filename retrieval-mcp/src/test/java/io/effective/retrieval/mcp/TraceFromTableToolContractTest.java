package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.mcp.tools.TraceFromTableTool;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T036) — the trace_from_table tool advertises its schema, parses inputs
 * (tableName/cursor/maxDepth/maxResults), and renders the two-section read-model.
 */
class TraceFromTableToolContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void descriptorExposesBoundedTraceContract() {
        TraceFromTableTool tool = new TraceFromTableTool(new McpRetrievalFacade(new CapturingService()));
        var descriptor = tool.descriptor();
        assertThat(tool.name()).isEqualTo("trace_from_table");
        assertThat(descriptor.name()).isEqualTo("trace_from_table");
        assertThat(descriptor.maxResponseSize()).isEqualTo(65536);
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void parsesInputsAndForwardsToTheService() {
        CapturingService service = new CapturingService();
        TraceFromTableTool tool = new TraceFromTableTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("tableName", "ORDERS", "maxDepth", 4, "maxResults", "7", "cursor", "cursor-2"));

        assertThat(service.lastTable).isEqualTo("ORDERS");
        assertThat(service.lastControls.maxDepth()).isEqualTo(4);
        assertThat(service.lastControls.maxResults()).isEqualTo(7);
        assertThat(service.lastCursor).isEqualTo("cursor-2");
        // Feature 524 (FR-004): the MCP tool fits each page on its served JSON bytes, measured exactly as served.
        TableTraceResult sample = TraceToolTestSupport.tableResult();
        assertThat(service.lastServedBytes.applyAsInt(sample)).isEqualTo(io.effective.retrieval.core.runtime.output
                .ResponseJson.toJson(TraceFromTableTool.toPayload(sample))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    void payloadRendersBothSectionsAndPerHopEvidence() throws Exception {
        TableTraceResult result = TraceToolTestSupport.tableResult();
        Map<String, Object> payload = TraceFromTableTool.toPayload(result);

        assertThat(payload).containsKeys("subject", "statementReadersWriters", "entityRepositoryMappers",
                "tests", "freshnessState", "diagnostics", "responseConfidence");
        String json = JSON.writeValueAsString(payload);
        assertThat(json).contains("\"table.read_by\"", "\"access\":\"READ\"",
                "\"class.implements_statement\"", "\"maps_to\"", "\"repository_for_entity\"",
                "\"advisory\":true");
        // best-effort tests honest-empty.
        assertThat(json).contains("\"tests\":[]");
    }

    private static final class CapturingService extends RetrievalService {
        private String lastTable;
        private RetrievalControls lastControls;
        private String lastCursor;

        private java.util.function.ToIntFunction<? super TableTraceResult> lastServedBytes;

        @Override
        public TableTraceResult traceFromTable(String tableName, RetrievalControls controls, String cursor,
                java.util.function.ToIntFunction<? super TableTraceResult> servedBytes) {
            this.lastServedBytes = servedBytes;
            this.lastTable = tableName;
            this.lastControls = controls;
            this.lastCursor = cursor;
            return TraceToolTestSupport.tableResult();
        }
    }
}
