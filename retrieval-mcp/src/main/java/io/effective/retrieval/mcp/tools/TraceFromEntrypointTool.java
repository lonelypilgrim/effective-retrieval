package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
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
 * Feature 169 — the {@code trace_from_entrypoint} MCP tool shim (cloned from {@code ImpactTool}/
 * {@code ExplainFlowTool}). Parses inputs, delegates to the shared facade, and projects the read-model.
 */
public class TraceFromEntrypointTool {
    private final McpRetrievalFacade facade;

    public TraceFromEntrypointTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "trace_from_entrypoint";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("trace_from_entrypoint",
                "Trace forward from an entrypoint to its handler, downstream calls, tables, and tests",
                "mcp/tools/trace_from_entrypoint.schema.json", "mcp/tools/trace_from_entrypoint.schema.json",
                65536, "FAST", List.of(), List.of("trace-navigation", "mcp-bounded-response"),
                "SUPPORTED", "");
    }

    public EntrypointTraceResult handle(Map<String, Object> input) {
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
        return facade.traceFromEntrypoint(string(values, "entrypoint"), string(values, "method"),
                controls, string(values, "cursor"), TraceFromEntrypointTool::servedBytes);
    }

    /** Feature 524: the UTF-8 length of the JSON text the server sends for this page. */
    static int servedBytes(EntrypointTraceResult result) {
        return ResponseJson.toJson(toPayload(result)).getBytes(StandardCharsets.UTF_8).length;
    }

    public static Map<String, Object> toPayload(EntrypointTraceResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", result.envelope().subject());

        List<Map<String, Object>> candidates = new ArrayList<>();
        for (EntrypointCandidate candidate : result.candidates()) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("artifactId", candidate.artifactId());
            c.put("kind", candidate.kind());
            c.put("matchedString", candidate.matchedString());
            c.put("specificityRank", candidate.specificityRank());
            c.put("specificityReason", candidate.specificityReason());
            c.put("httpMethods", candidate.httpMethods());
            c.put("handler", TraceHopPayload.of(candidate.handler()));
            c.put("unresolvedReason", candidate.unresolvedReason());
            candidates.add(c);
        }
        payload.put("candidates", candidates);
        payload.put("downstreamCalls", hops(result.downstreamCalls()));
        payload.put("tables", hops(result.tables()));
        payload.put("tests", hops(result.tests()));

        TraceEnvelopePayload.append(payload, result.envelope());
        payload.put("diagnostics", DiagnosticCompactor.compact(result.envelope().diagnostics()));
        return payload;
    }

    private static List<Map<String, Object>> hops(List<TraceHop> hops) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TraceHop hop : hops) {
            out.add(TraceHopPayload.of(hop));
        }
        return out;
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
