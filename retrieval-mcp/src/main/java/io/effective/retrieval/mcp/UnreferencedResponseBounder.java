package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.core.runtime.unreferenced.UnreferencedCursorCodec;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Delivery-only complete identity prefixes; the shared negative-search query remains authoritative. */
final class UnreferencedResponseBounder {
    private static final String WARNING = "find_unreferenced.delivery_truncated";
    private static final String REFUSED = "find_unreferenced.delivery_refused";
    private static final String ADVICE = "Reuse all original find_unreferenced arguments unchanged, including "
            + "mode, filters and productionOnly, and replace only cursor. Restart if either generation changes.";
    private static final Set<String> ERROR_CODES = Set.of("find_unreferenced.invalid_mode", "find_unreferenced.invalid_link_type",
            "find_unreferenced.link_type_wrong_mode", "find_unreferenced.invalid_glob", "find_unreferenced.invalid_limit",
            "find_unreferenced.invalid_cursor", "find_unreferenced.stale_cursor", "find_unreferenced.not_indexed");
    private static final List<String> OPTIONAL = List.of("generationId", "graphGenerationId", "freshness", "mode",
            "scopeEcho", "provenance", "cleanNegative");
    private final McpResponseSizer sizer;
    private final int limit;
    private final int originalSize;

    UnreferencedResponseBounder(McpResponseSizer sizer, PluginToolDescriptor descriptor, int originalSize) {
        this.sizer = sizer;
        this.limit = descriptor.maxResponseSize();
        this.originalSize = originalSize;
    }

    Object bound(Map<?, ?> source) {
        if ("find_unreferenced.invalid".equals(source.get("status"))
                || "find_unreferenced.not_indexed".equals(source.get("status"))) return boundedError(source);
        if (source.get("delivery") instanceof Map<?, ?> delivery && "summary".equals(delivery.get("mode")))
            return refusal(source, "envelope_too_large", null);
        Page page = validate(source);
        if (page == null) return refusal(source, "inconsistent_page", null);
        // Complete defaults make prefix sizes nonmonotone; N<=200 bounds this exhaustive search.
        for (int keep = page.rows.size(); keep > 0; keep--) {
            Map<String, Object> candidate = candidate(source, page, keep);
            if (fits(candidate)) return candidate;
        }
        return refusal(source, !page.rows.isEmpty() && fits(candidate(source, page, 0))
                ? "first_row_too_large" : "envelope_too_large", page);
    }

    private Page validate(Map<?, ?> source) {
        if (!"ok".equals(source.get("status")) || !text(source.get("caveat")) || !text(source.get("freshness"))
                || !text(source.get("generationId")) || !text(source.get("graphGenerationId"))
                || !text(source.get("mode")) || !Set.of("no_incoming", "no_test", "orphan").contains(source.get("mode"))
                || !(source.get("scopeEcho") instanceof Map<?, ?> scope) || integer(scope.get("effectiveLimit")) == null
                || integer(scope.get("effectiveLimit")) < 1 || integer(scope.get("effectiveLimit")) > 200
                || !(source.get("provenance") instanceof Map<?, ?> provenance)
                || !strings(provenance.get("evidenceLinkTypes"), false) || !strings(provenance.get("activePlugins"), true)
                || (source.get("cleanNegative") != null && !(source.get("cleanNegative") instanceof Boolean))) return null;
        Object diagnostics = source.get("diagnostics");
        if (diagnostics != null && (!(diagnostics instanceof List<?> list) || list.stream().anyMatch(d -> !(d instanceof Map<?, ?>)))) return null;
        Object raw = source.get("results");
        if (raw != null && !(raw instanceof List<?>)) return null;
        List<?> rows = raw instanceof List<?> list ? list : List.of();
        Integer total = integer(source.get("totalMatched"));
        Integer remaining = integer(source.containsKey("omittedCount") ? source.get("omittedCount") : 0);
        if (rows.size() > 200 || total == null || remaining == null || (long) rows.size() + remaining > total) return null;
        Object rawDefaults = source.get("resultsDefaults");
        if (rawDefaults != null && !(rawDefaults instanceof Map<?, ?>)) return null;
        Map<?, ?> defaults = rawDefaults instanceof Map<?, ?> map ? map : Map.of();
        if (rows.isEmpty() && !defaults.isEmpty()) return null;
        String key = source.get("generationId") + ":" + source.get("graphGenerationId");
        List<Map<String, Object>> expanded = new ArrayList<>();
        String previous = null;
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row)) return null;
            Map<String, Object> whole = copy(defaults);
            whole.putAll(copy(row));
            if (!text(whole.get("artifactId")) || !text(whole.get("kind"))) return null;
            for (String field : List.of("name", "qualifiedName", "module"))
                if (whole.get(field) != null && !(whole.get(field) instanceof String)) return null;
            String id = (String) whole.get("artifactId");
            // This is the producer's UTF16 comparator, not code-point or locale order.
            if ((previous != null && previous.compareTo(id) >= 0) || !roundTrips(key, id)) return null;
            previous = id;
            expanded.add(whole);
        }
        if (remaining > 0) {
            if (previous == null || !text(source.get("nextCursor"))) return null;
            var decoded = UnreferencedCursorCodec.decode((String) source.get("nextCursor"), key);
            if (decoded.invalid() || decoded.stale() || !previous.equals(decoded.lastEmittedArtifactId())) return null;
        } else if (source.get("nextCursor") != null && !"".equals(source.get("nextCursor"))) return null;
        int producerRows = rows.size();
        int original = originalSize;
        if (source.containsKey("delivery")) {
            if (!(source.get("delivery") instanceof Map<?, ?> prior) || !"page".equals(prior.get("mode"))) return null;
            Integer count = integer(prior.get("producerRows"));
            if (count == null || count < rows.size() || count > 200
                    || !Integer.valueOf(rows.size()).equals(integer(prior.get("returnedRows")))
                    || !Integer.valueOf(count - rows.size()).equals(integer(prior.get("byteOmittedCount")))
                    || !remaining.equals(integer(prior.get("remainingMatches"))) || remaining < count - rows.size()
                    || !(source.get("truncation") instanceof Map<?, ?> metadata)
                    || integer(metadata.get("measuredOriginalSize")) == null) return null;
            producerRows = count;
            original = integer(metadata.get("measuredOriginalSize"));
        }
        return new Page(expanded, total, remaining, producerRows, key, original);
    }

    private Map<String, Object> candidate(Map<?, ?> source, Page page, int keep) {
        Map<String, Object> out = copy(source);
        out.remove("resultsDefaults"); out.remove("nextCursor"); out.remove("followUpHints");
        out.put("results", new ArrayList<>(page.rows.subList(0, keep)));
        int remaining = page.remaining + page.rows.size() - keep;
        out.put("omittedCount", remaining);
        if (keep > 0 && remaining > 0) {
            String cursor = UnreferencedCursorCodec.encode(page.key, (String) page.rows.get(keep - 1).get("artifactId"));
            out.put("nextCursor", cursor);
            out.put("followUpHints", List.of(Map.of("tool", "find_unreferenced", "suggestedParameters", Map.of("cursor", cursor), "reason", ADVICE)));
        }
        List<Object> diagnostics = new ArrayList<>();
        if (source.get("diagnostics") instanceof List<?> original)
            for (Object item : original) if (!(item instanceof Map<?, ?> d) || !WARNING.equals(d.get("code"))) diagnostics.add(item);
        diagnostics.add(Map.of("code", WARNING, "severity", "WARN", "message",
                "Delivery withheld complete identities from this producer page. totalMatched and original warnings cover the original query; "
                        + "omittedCount includes byte-withheld rows and later matches. Absence is not evidence of absence."));
        out.put("diagnostics", diagnostics);
        Map<String, Object> delivery = new LinkedHashMap<>();
        delivery.put("mode", "page"); delivery.put("producerRows", page.producerRows); delivery.put("returnedRows", keep);
        delivery.put("byteOmittedCount", page.producerRows - keep); delivery.put("remainingMatches", remaining);
        delivery.put("reason", "response_too_large"); delivery.put("scope", "producer_page");
        out.put("delivery", delivery); out.put("truncated", true);
        return measured(out, "response_too_large", page.original, List.of());
    }

    private Map<String, Object> refusal(Map<?, ?> source, String reason, Page page) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", REFUSED); out.put("caveat", FindUnreferencedReadModel.CAVEAT); out.put("truncated", true);
        out.put("diagnostics", List.of(Map.of("code", REFUSED, "severity", "WARN", "message",
                "No complete safe page could be delivered. This is not an empty result or a finding of absence. "
                        + "Inspect the original query and use the CLI with the same controls if necessary. "
                        + "A larger cached bound cannot bypass the reader ceiling; restart after a generation change.")));
        if (page != null) out.put("knownCounts", Map.of("totalMatched", page.total, "producerRows", page.producerRows,
                "remainingMatches", page.remaining + page.rows.size()));
        List<String> omitted = new ArrayList<>();
        for (String field : OPTIONAL) if (source.get(field) != null) omitted.add(field);
        if (source.containsKey("diagnostics")) omitted.add("diagnostics");
        int original = page == null ? originalSize : page.original;
        if (page != null) for (String field : OPTIONAL) {
            if (source.get(field) == null) continue;
            out.put(field, source.get(field)); omitted.remove(field);
            measured(out, reason, original, omitted);
            if (!fits(out)) { out.remove(field); omitted.add(field); }
        }
        return measured(out, reason, original, omitted);
    }

    private Object boundedError(Map<?, ?> source) {
        if (!(source.get("diagnostics") instanceof List<?> diagnostics)) return refusal(source, "inconsistent_page", null);
        List<Map<String, Object>> retained = new ArrayList<>();
        for (Object item : diagnostics) {
            if (!(item instanceof Map<?, ?> diagnostic) || !text(diagnostic.get("code")) || !ERROR_CODES.contains(diagnostic.get("code"))) continue;
            String code = (String) diagnostic.get("code");
            if ("find_unreferenced.not_indexed".equals(source.get("status")) != "find_unreferenced.not_indexed".equals(code)) continue;
            retained.add(Map.of("code", code, "severity", "WARN", "message", code.equals("find_unreferenced.not_indexed")
                    ? "Index the project before querying."
                    : "Correct the request using get_tool_docs for find_unreferenced. Restart without a cursor for invalid or stale cursors."));
        }
        if (retained.isEmpty()) return refusal(source, "inconsistent_page", null);
        // A real producer emits one stable validation diagnostic; duplicates never make an unbounded carrier.
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", source.get("status")); out.put("caveat", FindUnreferencedReadModel.CAVEAT);
        out.put("diagnostics", List.of(retained.getFirst())); out.put("truncated", true);
        if (source.get("delivery") instanceof Map<?, ?> delivery && "summary".equals(delivery.get("mode")))
            out.put("delivery", Map.of("mode", "summary", "resumable", false, "message",
                    "Fetch the same handle with standard or full delivery before continuing the original query."));
        return measured(out, "envelope_too_large", originalSize, List.of("originalErrorDetails"));
    }

    private Map<String, Object> measured(Map<String, Object> out, String reason, int original, List<String> omitted) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("reason", reason); metadata.put("maxResponseSize", limit); metadata.put("measuredOriginalSize", original);
        metadata.put("returnedSize", 0); metadata.put("sizeUnit", McpResponseSizer.SIZE_UNIT);
        if (!omitted.isEmpty()) metadata.put("omittedFields", List.copyOf(omitted));
        out.put("truncation", metadata);
        for (int i = 0; i < 8; i++) {
            int size = sizer.estimateUtf8Bytes(out);
            if (metadata.get("returnedSize").equals(size)) break;
            metadata.put("returnedSize", size);
        }
        return out;
    }

    private boolean fits(Object value) {
        var size = sizer.estimate(value, limit);
        return !size.serializationFallback() && !size.exceededLimit() && size.bytes() <= limit;
    }
    private static boolean roundTrips(String key, String id) {
        var decoded = UnreferencedCursorCodec.decode(UnreferencedCursorCodec.encode(key, id), key);
        return !decoded.invalid() && !decoded.stale() && id.equals(decoded.lastEmittedArtifactId());
    }
    private static Integer integer(Object value) {
        if (!(value instanceof Number number)) return null;
        try { int result = new BigDecimal(number.toString()).intValueExact(); return result < 0 ? null : result; }
        catch (NumberFormatException | ArithmeticException ex) { return null; }
    }
    private static boolean text(Object value) { return value instanceof String s && !s.isBlank(); }
    private static boolean strings(Object value, boolean optional) {
        if (value == null) return optional;
        return value instanceof List<?> list && (optional || !list.isEmpty()) && list.stream().allMatch(UnreferencedResponseBounder::text);
    }
    private static Map<String, Object> copy(Map<?, ?> source) {
        Map<String, Object> out = new LinkedHashMap<>(); source.forEach((key, value) -> out.put(String.valueOf(key), value)); return out;
    }
    private record Page(List<Map<String, Object>> rows, int total, int remaining, int producerRows, String key, int original) { }
}
