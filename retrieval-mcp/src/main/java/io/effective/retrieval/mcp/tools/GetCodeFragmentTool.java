package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 149: the {@code get_code_fragment} MCP tool — returns the exact source code fragment
 * for a specific artifact. Delegates to the SHARED {@link McpRetrievalFacade#getCodeFragment}
 * (the same path the CLI {@code get-fragment} command uses), so the two surfaces return identical
 * results for identical inputs (MCP/CLI parity).
 *
 * <p>READ-ONLY: no indexing, no re-index. Bounded by {@code maxResponseSize=262144}.
 * The tool requires a {@code projectRoot} input (same pattern as {@code search_source}) so the
 * service can resolve relative source paths from the index.
 */
public class GetCodeFragmentTool {

    public static final int MAX_RESPONSE_SIZE = 262_144;

    // Feature 177 (FR-001): slim served description; lossless prose preserved in MANUAL (FR-010/FIX 1).
    private static final String DESCRIPTION =
            "Return the exact source-code fragment (text snippet) for one artifact id, with surrounding "
            + "context lines and provenance.";

    public static final String MANUAL =
            "Return the exact source code fragment for a specific artifact by ID. Resolves the "
            + "artifact's source path (via primary or selected evidence), applies optional context "
            + "lines, and returns the bounded content with provenance metadata. READ-ONLY: no "
            + "indexing. Requires projectRoot so relative source paths from the index can be "
            + "resolved against the working tree. Bounded at 262144 bytes; large fragments are "
            + "truncated at a byte boundary. Use evidenceIndex to select non-primary source "
            + "locations when an artifact has multiple evidence entries.";

    private final McpRetrievalFacade facade;

    public GetCodeFragmentTool() {
        this.facade = null;
    }

    public GetCodeFragmentTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "get_code_fragment";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor(
                "get_code_fragment",
                DESCRIPTION,
                "mcp/tools/get_code_fragment.schema.json",
                "mcp/tools/get_code_fragment.schema.json",
                MAX_RESPONSE_SIZE,
                "FAST",
                List.of(),
                List.of("artifact-search", "mcp-bounded-response"),
                "SUPPORTED",
                "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("GetCodeFragmentTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 176 (FR-013): canonical camelCase only; snake_case aliases removed.
        String artifactId = string(values, "artifactId", "");
        String projectRootStr = string(values, "projectRoot", "");
        Integer evidenceIndex = integer(values, "evidenceIndex", null);
        int contextLines = intWithDefault(values, "contextLines", 0);

        Path projectRoot = projectRootStr.isBlank() ? null : Path.of(projectRootStr);
        FragmentResult result = facade.getCodeFragment(artifactId, evidenceIndex, contextLines, projectRoot);
        return toPayload(result);
    }

    /**
     * Maps a {@link FragmentResult} to the JSON payload shape defined by
     * {@code get_code_fragment.schema.json} (FR-007).
     */
    public static Map<String, Object> toPayload(FragmentResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("artifactId", result.artifactId());
        payload.put("generationId", result.generationId());
        payload.put("path", result.path());
        payload.put("lineStart", result.lineStart());
        payload.put("lineEnd", result.lineEnd());
        payload.put("evidenceIndex", result.evidenceIndex());
        payload.put("content", result.content());
        payload.put("truncated", result.truncated());
        payload.put("note", result.note());
        payload.put("diagnostics", diagnosticsPayload(result.diagnostics()));
        return payload;
    }

    private static List<Map<String, Object>> diagnosticsPayload(List<Diagnostic> diagnostics) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Diagnostic d : diagnostics) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("code", d.code());
            entry.put("severity", d.severity().name());
            entry.put("message", d.message());
            entry.put("recommendedAction", d.recommendedAction());
            entry.put("producer", d.producer());
            out.add(entry);
        }
        return out;
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    private static Integer integer(Map<String, Object> values, String key, Integer fallback) {
        Object value = values.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String s = String.valueOf(value).trim();
        return s.isBlank() ? fallback : Integer.parseInt(s);
    }

    private static int intWithDefault(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String s = String.valueOf(value).trim();
        return s.isBlank() ? fallback : Integer.parseInt(s);
    }
}
