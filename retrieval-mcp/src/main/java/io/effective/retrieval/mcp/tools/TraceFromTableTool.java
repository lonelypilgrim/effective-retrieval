package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.render.TraceHopPayload;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Feature 169 — the {@code trace_from_table} MCP tool shim. Parses inputs, delegates to the shared
 * facade, and projects the two opposite-direction sections + best-effort tests tail.
 */
public class TraceFromTableTool {
    private final McpRetrievalFacade facade;

    public TraceFromTableTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "trace_from_table";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("trace_from_table",
                "Trace reverse from a table to its statement readers/writers, entity/repository mappers, "
                        + "and tests",
                "mcp/tools/trace_from_table.schema.json", "mcp/tools/trace_from_table.schema.json",
                65536, "FAST", List.of(), List.of("trace-navigation", "mcp-bounded-response"),
                "SUPPORTED", "");
    }

    public TableTraceResult handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        RetrievalControls defaults = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(defaults.minScore(),
                integer(values, "maxResults", defaults.maxResults()),
                integer(values, "maxResponseSize", defaults.maxResponseSize()),
                defaults.maxHops(),
                integer(values, "maxDepth", defaults.maxDepth()),
                defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(),
                Set.of(), Set.of());
        // Feature 524 (FR-004, plan D3): each page is fitted to maxResponseSize on its served JSON bytes.
        return facade.traceFromTable(string(values, "tableName"), controls, string(values, "cursor"),
                TraceFromTableTool::servedBytes);
    }

    /** Feature 524: the UTF-8 length of the JSON text the server sends for this page. */
    static int servedBytes(TableTraceResult result) {
        return ResponseJson.toJson(toPayload(result)).getBytes(StandardCharsets.UTF_8).length;
    }

    public static Map<String, Object> toPayload(TableTraceResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", result.envelope().subject());

        List<Map<String, Object>> readers = new ArrayList<>();
        for (StatementReaderWriter row : result.statementReadersWriters()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("statement", TraceHopPayload.of(row.statement()));
            r.put("access", row.access().name());
            r.put("mapperType", TraceHopPayload.of(row.mapperType()));
            if (row.omittedMapperTypes() > 0) { // Feature 447: absent when 0, so pre-447 bytes hold
                r.put("omittedMapperTypes", row.omittedMapperTypes());
            }
            readers.add(r);
        }
        payload.put("statementReadersWriters", readers);

        List<Map<String, Object>> mappers = new ArrayList<>();
        for (EntityRepositoryMapper row : result.entityRepositoryMappers()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("entity", TraceHopPayload.of(row.entity()));
            m.put("repository", TraceHopPayload.of(row.repository()));
            if (row.omittedRepositories() > 0) {
                m.put("omittedRepositories", row.omittedRepositories());
            }
            mappers.add(m);
        }
        payload.put("entityRepositoryMappers", mappers);

        List<Map<String, Object>> tests = new ArrayList<>();
        for (TraceHop hop : result.tests()) {
            tests.add(TraceHopPayload.of(hop));
        }
        payload.put("tests", tests);

        TraceEnvelopePayload.append(payload, result.envelope());
        payload.put("diagnostics", DiagnosticCompactor.compact(result.envelope().diagnostics()));
        return payload;
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null || String.valueOf(value).isBlank() ? fallback
                : Integer.parseInt(String.valueOf(value));
    }
}
