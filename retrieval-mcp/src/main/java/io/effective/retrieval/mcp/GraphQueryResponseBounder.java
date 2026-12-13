package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ArrayDefaultsHoister;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Packs canonical query_graph results without changing graph computation or inventing continuation. */
final class GraphQueryResponseBounder {
    private final McpResponseSizer sizer;
    private final int limit;
    private final int originalSize;

    GraphQueryResponseBounder(McpResponseSizer sizer, PluginToolDescriptor descriptor, int originalSize) {
        this.sizer = sizer;
        this.limit = descriptor.maxResponseSize();
        this.originalSize = originalSize;
    }

    Object bound(Map<?, ?> page) {
        if (page.containsKey("error")) {
            boolean rejected = "invalid_parameters".equals(page.get("error")) && "query_graph".equals(page.get("tool"))
                    && page.get("code") instanceof String code && code.startsWith("graph_query.") && code.length() <= 128;
            return refusal(page, rejected ? "envelope_too_large" : "inconsistent_page", null, rejected);
        }
        List<?> rows = validRows(page);
        if (rows == null) return refusal(page, "inconsistent_page", null, false);
        int count = rows.size();
        if (count == 0) return refusal(page, "envelope_too_large", 0, false);
        Map<String, Object> best = candidate(page, rows, 1);
        int lo = fits(best) ? 1 : 0;
        int threshold = ArrayDefaultsHoister.DEFAULT_MIN_ARRAY_SIZE;
        int hi = Math.min(count, threshold - 1);
        if (count >= threshold) {
            Map<String, Object> hoisted = candidate(page, rows, threshold);
            if (fits(hoisted)) { lo = threshold; hi = count; best = hoisted; }
        }
        if (lo == 0) return refusal(page, fits(candidate(page, rows, 0))
                ? "first_row_too_large" : "envelope_too_large", count, false);
        while (lo < hi) {
            int mid = lo + (hi - lo + 1) / 2;
            Map<String, Object> attempt = candidate(page, rows, mid);
            if (fits(attempt)) { lo = mid; best = attempt; }
            else hi = mid - 1;
        }
        // A local boundary is sufficient; compaction need not be globally monotone.
        while (lo < count) {
            Map<String, Object> next = candidate(page, rows, lo + 1);
            if (!fits(next)) break;
            lo++;
            best = next;
        }
        return best;
    }

    private static List<?> validRows(Map<?, ?> page) {
        Object mode = page.get("mode");
        if (!("nodes".equals(mode) || "buckets".equals(mode)) || !(page.get(mode) instanceof List<?> rows)
                || page.containsKey("nodes".equals(mode) ? "buckets" : "nodes")
                || !(page.get("freshness") instanceof String) || !nonnegative(page.get("expansionCount"))
                || !(page.get("truncated") instanceof Boolean) || !(page.get("diagnostics") instanceof List<?> diagnostics)
                || diagnostics.stream().anyMatch(d -> !(d instanceof Map<?, ?>))) return null;
        if (page.containsKey("completeness") && (!(page.get("completeness") instanceof Map<?, ?> completeness)
                || (completeness.get("bounds") != null && !(completeness.get("bounds") instanceof List<?>)))) return null;
        boolean nodes = "nodes".equals(mode);
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row) || !(row.get(nodes ? "artifactId" : "key") instanceof String id)
                    || id.isBlank() || !nonnegative(row.get(nodes ? "depth" : "count"))) return null;
            if (nodes) for (String field : List.of("kind", "module", "sourceLocation")) {
                if (row.get(field) != null && !(row.get(field) instanceof String)) return null;
            }
        }
        return rows;
    }

    private static boolean nonnegative(Object value) {
        return (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
                && ((Number) value).longValue() >= 0;
    }

    private Map<String, Object> candidate(Map<?, ?> page, List<?> rows, int keep) {
        String mode = (String) page.get("mode");
        Map<String, Object> completeness = page.get("completeness") instanceof Map<?, ?> existing ? copy(existing) : new LinkedHashMap<>();
        List<Object> bounds = completeness.get("bounds") instanceof List<?> existing ? new ArrayList<>(existing) : new ArrayList<>();
        bounds.add(Map.of("name", "maxResponseSize", "limit", limit, "relaxable", false));
        completeness.put("state", "truncated");
        completeness.put("bounds", bounds);
        Map<String, Object> out = new LinkedHashMap<>();
        page.forEach((key, value) -> {
            if (mode.equals(key)) {
                out.put("completeness", completeness);
                out.put(mode, List.copyOf(rows.subList(0, keep)));
            } else if (!"completeness".equals(key)) out.put(String.valueOf(key), value);
        });
        List<Object> diagnostics = new ArrayList<>((List<?>) page.get("diagnostics"));
        diagnostics.add(Map.of("code", "graph_query.truncated", "severity", "WARN",
                "message", "MCP delivery withheld complete rows. Change selectors or filters to narrow the query; "
                        + "lowering limit does not provide continuation or guarantee access to withheld rows.",
                "details", Map.of("bound", "maxResponseSize", "droppedResults", rows.size() - keep)));
        out.put("diagnostics", diagnostics);
        out.put("truncated", true);
        return measured(out, "response_too_large", rows.size() - keep);
    }

    private Map<String, Object> refusal(Map<?, ?> page, String reason, Integer dropped, boolean rejected) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "query_graph.delivery_refused");
        out.put("truncated", true);
        String recovery = rejected ? "Correct or remove the rejected parameter and retry." : switch (reason) {
            case "first_row_too_large" -> "Change selectors or filters to exclude the oversized row; "
                    + "no input shrinks an individual row. Changing limit is not continuation.";
            case "envelope_too_large" -> "Shorten echoed from, edgeTypes or where input; limit does not shorten echoed inputs.";
            default -> "Report the inconsistent query result shape.";
        };
        out.put("diagnostics", List.of(Map.of("code", "query_graph.delivery_refused", "severity", "WARN",
                "message", "MCP delivery failed; this is not an empty graph answer. " + recovery)));
        if (rejected) for (String key : List.of("error", "code", "tool")) out.put(key, page.get(key));
        measured(out, reason, dropped);
        if (!rejected) for (String key : List.of("mode", "freshness", "expansionCount")) {
            Object value = page.get(key);
            boolean valid = switch (key) {
                case "mode" -> "nodes".equals(value) || "buckets".equals(value);
                case "freshness" -> value instanceof String text && !text.isBlank();
                default -> nonnegative(value);
            };
            if (valid) {
                out.put(key, value);
                measured(out, reason, dropped);
                if (!fits(out)) out.remove(key);
            }
        }
        return measured(out, reason, dropped);
    }

    private Map<String, Object> measured(Map<String, Object> out, String reason, Integer dropped) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("maxResponseSize", limit);
        metadata.put("measuredOriginalSize", originalSize);
        metadata.put("returnedSize", 0);
        metadata.put("sizeUnit", McpResponseSizer.SIZE_UNIT);
        metadata.put("reason", reason);
        if (dropped != null) metadata.put("droppedResults", dropped);
        out.put("truncation", metadata);
        for (int i = 0; i < 8; i++) {
            int size = sizer.estimateUtf8Bytes(out);
            if (metadata.get("returnedSize").equals(size)) break;
            metadata.put("returnedSize", size);
        }
        return out;
    }

    private boolean fits(Object value) {
        var estimate = sizer.estimate(value, limit);
        return !estimate.serializationFallback() && !estimate.exceededLimit() && estimate.bytes() <= limit;
    }

    private static Map<String, Object> copy(Map<?, ?> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        input.forEach((key, value) -> out.put(String.valueOf(key), value));
        return out;
    }
}
