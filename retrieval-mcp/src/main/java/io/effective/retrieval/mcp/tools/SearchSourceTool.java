package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.core.runtime.source.SourceHit;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 105: the {@code search_source} MCP tool — a lexical/source-content FALLBACK, subordinate to typed
 * {@code search_artifacts}. Delegates to the SHARED {@link SourceContentSearchService} (the same path the CLI
 * {@code source-search} command uses), so the two surfaces return consistent results.
 *
 * <p>Use ONLY when no typed plugin owns the domain or {@code search_artifacts} is empty. The result carries
 * no ranking score and no confidence band — it never reorders or outranks typed/fact results. Bounded:
 * deterministic {@code path:line} hits with snippet windows + {@code total}/{@code returned}/{@code hasMore}.
 */
public class SearchSourceTool {
    private static final int MAX_RESPONSE_SIZE = SourceSearchRequest.MAX_RESPONSE_SIZE_CEILING;
    // Feature 177 (FR-001): slim served description; lossless prose preserved in MANUAL (FR-010/FIX 1).
    private static final String DESCRIPTION =
            "Lexical fallback that searches raw source text for file:line snippet hits when no typed artifact "
            + "owns the query.";

    public static final String MANUAL =
            "Lexical source-content FALLBACK, subordinate to search_artifacts. Use ONLY when no typed plugin "
            + "owns the domain or search_artifacts is empty (deterministic facts > lexical hits). Returns "
            + "bounded, deterministic file:line hits with snippet windows over the project's selected file "
            + "set (honoring profile include/exclude, default generated-dir excludes, and secret-skip); it "
            + "never reorders or outranks typed/fact results.";

    private final SourceContentSearchService service;

    public SearchSourceTool() {
        this.service = new SourceContentSearchService();
    }

    public SearchSourceTool(SourceContentSearchService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    public String name() {
        return "search_source";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("search_source", DESCRIPTION,
                "mcp/tools/search_source.schema.json", "mcp/tools/search_source.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("source-content-search", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        String projectRoot = string(values, "projectRoot", "");
        if (projectRoot.isBlank()) {
            throw new IllegalArgumentException("search_source requires projectRoot");
        }
        // Feature 179 (US5/FR-038): STANDARD (the single default) is a documented NO-OP for search_source,
        // but an UNKNOWN detailLevel VALUE is still rejected (no silent fallback). Absent-arg behavior is
        // byte-identical to the legacy projection no-op (parse-to-validate only — never read into a control).
        io.effective.retrieval.core.api.model.DetailLevel.parse(string(values, "detailLevel", null));
        SourceSearchRequest request = new SourceSearchRequest(
                string(values, "query", ""),
                integer(values, "maxResults", SourceSearchRequest.DEFAULT_MAX_RESULTS),
                integer(values, "maxResponseSize", SourceSearchRequest.DEFAULT_MAX_RESPONSE_SIZE),
                integer(values, "maxContextLines", SourceSearchRequest.DEFAULT_MAX_CONTEXT_LINES),
                integer(values, "maxLineLength", SourceSearchRequest.DEFAULT_MAX_LINE_LENGTH),
                string(values, "pathPrefix", null),
                string(values, "pathGlob", null),
                string(values, "extension", null));
        return toPayload(service.search(Path.of(projectRoot), request));
    }

    /** Maps the shared service result to the bounded JSON output payload (search_source.schema.json). */
    public static Map<String, Object> toPayload(SourceSearchResult result) {
        List<Map<String, Object>> hits = new ArrayList<>();
        for (SourceHit hit : result.hits()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", hit.path());
            entry.put("line", hit.line());
            entry.put("column", hit.column());
            entry.put("snippet", hit.snippet());
            hits.add(entry);
        }
        List<Map<String, Object>> diagnostics = new ArrayList<>();
        for (Diagnostic diagnostic : result.diagnostics()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("code", diagnostic.code());
            entry.put("severity", diagnostic.severity().name());
            entry.put("message", diagnostic.message());
            entry.put("recommendedAction", diagnostic.recommendedAction());
            entry.put("producer", diagnostic.producer());
            diagnostics.add(entry);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("hits", hits);
        payload.put("total", result.total());
        payload.put("returned", result.returned());
        payload.put("hasMore", result.hasMore());
        payload.put("followupHandles", result.followupHandles());
        payload.put("diagnostics", diagnostics);
        // Feature 083: the unified pageInfo envelope (CONCISE is a documented NO-OP for source-search).
        payload.put("pageInfo", result.pageInfo() == null ? null : PageInfoPayload.of(result.pageInfo()));
        return payload;
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null || String.valueOf(value).isBlank() ? fallback : Integer.parseInt(String.valueOf(value));
    }
}
