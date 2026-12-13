package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.runtime.smells.SmellCursor;
import io.effective.retrieval.mcp.tools.DetectSmellsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Transport-only packing of canonical, uncompacted smell pages; never invokes the producer. */
final class SmellResponseBounder {
    private final McpResponseSizer sizer;
    private final int limit;
    private final int originalSize;

    SmellResponseBounder(McpResponseSizer sizer, PluginToolDescriptor descriptor, int originalSize) {
        this.sizer = sizer;
        this.limit = descriptor.maxResponseSize();
        this.originalSize = originalSize;
    }

    Object bound(Map<?, ?> page, Map<String, Object> arguments) {
        Position position = position(page, arguments);
        if (position == null) return refusal(page, "inconsistent_page", null);
        int count = position.rows().size();
        if (count == 0) return refusal(page, "envelope_too_large", 0);
        Map<String, Object> best = candidate(page, position, 1);
        int lo = fits(best) ? 1 : 0;
        if (count >= 8) {
            Map<String, Object> hoisted = candidate(page, position, 8);
            if (fits(hoisted)) { lo = 8; best = hoisted; }
        }
        if (lo == 0) {
            String reason = fits(candidate(page, position, 0)) ? "first_finding_too_large" : "envelope_too_large";
            return refusal(page, reason, count);
        }
        int hi = count;
        while (lo < hi) {
            int mid = lo + (hi - lo + 1) / 2;
            Map<String, Object> attempt = candidate(page, position, mid);
            if (fits(attempt)) { lo = mid; best = attempt; }
            else hi = mid - 1;
        }
        return best;
    }

    private static Position position(Map<?, ?> page, Map<String, Object> arguments) {
        if (arguments == null || !(page.get("findings") instanceof List<?> rows)
                || !(page.get("scopeEcho") instanceof Map<?, ?>) || !(page.get("freshness") instanceof String)
                || !(page.get("status") instanceof String) || !(page.get("diagnostics") instanceof List<?>)) return null;
        Integer count = nonnegativeInt(page.get("findingsCount"));
        Integer omitted = nonnegativeInt(page.getOrDefault("omittedCount", null));
        if (!page.containsKey("omittedCount")) omitted = 0;
        if (count == null || omitted == null || count != rows.size()) return null;
        int start = SmellCursor.decode(DetectSmellsTool.toRequest(arguments).cursor());
        if ((long) start + count > Integer.MAX_VALUE || (long) omitted + count > Integer.MAX_VALUE) return null;
        Object next = page.get("nextCursor");
        if (omitted > 0 ? !SmellCursor.encode(start + count).equals(next) : next != null) return null;
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> finding) || !(finding.get("confidence") instanceof String band)) return null;
            try { Confidence.valueOf(band); } catch (IllegalArgumentException ex) { return null; }
        }
        return new Position(rows, start, omitted);
    }

    private static Integer nonnegativeInt(Object value) {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) return null;
        long n = ((Number) value).longValue();
        return n < 0 || n > Integer.MAX_VALUE ? null : (int) n;
    }

    private Map<String, Object> candidate(Map<?, ?> page, Position position, int keep) {
        Map<String, Object> out = copy(page);
        List<?> rows = position.rows().subList(0, keep);
        out.put("findings", List.copyOf(rows));
        out.put("findingsCount", keep);
        int omitted = position.omitted() + position.rows().size() - keep;
        out.put("omittedCount", omitted);
        out.remove("nextCursor");
        if (keep > 0 && omitted > 0) out.put("nextCursor", SmellCursor.encode(position.start() + keep));
        List<Confidence> bands = new ArrayList<>();
        for (Object row : rows) bands.add(Confidence.valueOf((String) ((Map<?, ?>) row).get("confidence")));
        var confidence = ResponseConfidenceCalculator.fromConfidences(bands);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("highest", confidence.highest() == null ? null : confidence.highest().name());
        summary.put("lowest", confidence.lowest() == null ? null : confidence.lowest().name());
        summary.put("countsByBand", confidence.countsByBand());
        out.put("responseConfidence", summary);
        List<Object> diagnostics = new ArrayList<>((List<?>) page.get("diagnostics"));
        diagnostics.add(diagnostic(false));
        out.put("diagnostics", diagnostics);
        out.put("truncated", true);
        return measured(out, "response_too_large", position.rows().size() - keep);
    }

    private Map<String, Object> refusal(Map<?, ?> page, String reason, Integer dropped) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "detect_smells.delivery_refused");
        out.put("findingsCount", 0);
        out.put("truncated", true);
        out.put("diagnostics", List.of(diagnostic(true)));
        measured(out, reason, dropped);
        // Preserve available identity only when it does not displace the mandatory disclosure.
        for (String key : List.of("freshness", "generationId", "graphGenerationId")) {
            if (page.get(key) instanceof String value && !value.isBlank()) {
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
        // Only the decimal width of returnedSize can change on each iteration.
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

    private static Map<String, Object> diagnostic(boolean refusal) {
        return Map.of("code", refusal ? "detect_smells.delivery_refused" : "retrieval.response_truncated",
                "severity", "WARN", "message", refusal ? "The MCP byte limit prevents delivery; this is not an empty scan."
                        : "The MCP byte limit withheld complete smell findings.",
                "recommendedAction", refusal ? "Use the CLI smells command with the same scan controls to retrieve findings without the MCP byte limit."
                        : "Continue with nextCursor and the same scan controls.");
    }

    private static Map<String, Object> copy(Map<?, ?> page) {
        Map<String, Object> out = new LinkedHashMap<>();
        page.forEach((key, value) -> out.put(String.valueOf(key), value));
        return out;
    }

    private record Position(List<?> rows, int start, int omitted) { }
}
