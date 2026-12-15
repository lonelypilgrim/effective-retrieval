package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.runtime.impact.multi.OriginCursor;
import io.effective.retrieval.core.runtime.output.ArrayDefaultsHoister;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Impact's contiguous rows and the metadata that must describe the delivered prefix. */
record ImpactRows(Map<?, ?> page, List<?> rows) implements RowCarrier {
    private static final String CODE = "retrieval.response_truncated";
    private static final Set<String> REPLACED_BOUNDS = Set.of("maxResults", "maxResponseSize", "mcpDeliveryBytes");

    @Override
    public int size() {
        return rows.size();
    }

    @Override
    public Map<String, Object> keepFirst(int keep) {
        Map<String, Object> owned = new LinkedHashMap<>();
        owned.put("impacted", List.copyOf(rows.subList(0, keep)));
        owned.put("impactedDefaults", keep == 0 ? null : page.get("impactedDefaults"));
        return owned;
    }

    /** Called before sizing each candidate, including both passes of a cached-result read. */
    Map<String, Object> reconcile(Map<String, Object> candidate, int keep, McpTruncationMetadata metadata) {
        Position position = position();
        String cursor = position != null && keep > 0 && position.start() + keep < position.total()
                ? cursor(position.start() + keep) : null;
        Map<String, Object> info = copy(page.get("pageInfo"));
        info.put("returned", keep);
        info.remove("byteEstimate");
        info.remove("tokenEstimate");
        info.remove("cursor");
        info.remove("omittedCount");
        if (position != null) {
            info.put("total", position.total());
            int remaining = position.total() - position.start() - keep;
            info.put("omittedCount", remaining);
            info.put("hasMore", remaining > 0);
            if (cursor != null) info.put("cursor", cursor);
        } else {
            // An inconsistent position cannot justify a total, omitted count or resumable cursor.
            info.remove("total");
            info.put("hasMore", true);
        }
        Map<String, Object> continuation = null;
        McpFollowUpHint hint = hint(cursor, keep, position != null);
        if (cursor != null) {
            continuation = new LinkedHashMap<>();
            continuation.put("cursor", cursor);
            continuation.put("offset", position.start() + keep);
            continuation.put("hasMore", true);
            Map<String, Object> prior = copy(page.get("continuation"));
            Object query = prior.get("followupQuery");
            Object oldCursor = prior.get("cursor");
            String suffix = " --cursor " + oldCursor;
            if (oldCursor instanceof String && query instanceof String command && command.endsWith(suffix)) {
                continuation.put("followupQuery", command.substring(0, command.length() - suffix.length()) + " --cursor " + cursor);
            }
            continuation.put("narrowingHints", List.of(hint.reason()));
        }
        candidate.put("pageInfo", info);
        candidate.put("responseConfidence", confidence(keep));
        candidate.put("diagnostics", diagnostics(page.get("diagnostics")));
        candidate.put("truncation", accumulated(metadata));
        candidate.put("followUpHints", List.of(hint));
        // Insert missing terminal-page fields in the producer's semantic order; never append a
        // completeness warning behind the rows or move an existing identity/evidence field.
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (var entry : candidate.entrySet()) {
            String key = entry.getKey();
            if (key.equals("completeness") || key.equals("continuation")) continue;
            if (key.equals("impacted")) ordered.put("completeness", completeness(keep, metadata.maxResponseSize(), false));
            ordered.put(key, entry.getValue());
            if (key.equals("freshnessState") && continuation != null) ordered.put("continuation", continuation);
        }
        return ordered;
    }

    Map<String, Object> minimal(McpTruncationMetadata metadata, boolean withHint) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("truncated", true);
        out.put("freshnessState", page.get("freshnessState"));
        out.put("completeness", completeness(0, metadata.maxResponseSize(), true));
        out.put("truncation", accumulated(metadata));
        out.put("diagnostics", diagnostics(null));
        if (withHint) out.put("followUpHints", List.of(hint(null, 0, false)));
        return out;
    }

    private Map<String, Object> completeness(int keep, int bound, boolean minimal) {
        Map<String, Object> prior = copy(page.get("completeness"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", keep > 0 ? "truncated" : "budget-partial");
        List<Object> bounds = new ArrayList<>();
        if (!minimal && prior.get("bounds") instanceof Collection<?> oldBounds) {
            for (Object item : oldBounds) {
                if (!(item instanceof Map<?, ?> map) || !REPLACED_BOUNDS.contains(String.valueOf(map.get("name")))) bounds.add(item);
            }
        }
        bounds.add(Map.of("name", "mcpDeliveryBytes", "limit", bound, "relaxable", false));
        out.put("bounds", bounds);
        if (prior.containsKey("posture")) out.put("posture", prior.get("posture"));
        return out;
    }

    private Object confidence(int keep) {
        List<Confidence> values = new ArrayList<>();
        Object defaultConfidence = copy(page.get("impactedDefaults")).get("confidence");
        for (Object row : rows.subList(0, keep)) {
            if (!(row instanceof Map<?, ?> map)) continue;
            Object value = map.containsKey("confidence") ? map.get("confidence") : defaultConfidence;
            if (value instanceof Confidence band) values.add(band);
            else if (value instanceof String name) {
                try {
                    values.add(Confidence.valueOf(name));
                } catch (IllegalArgumentException ignored) {
                    // An unrecognised band contributes no invented evidence.
                }
            }
        }
        return values.isEmpty() ? null : ResponseConfidenceCalculator.fromConfidences(values);
    }

    private static List<Object> diagnostics(Object original) {
        List<Object> out = new ArrayList<>();
        if (original instanceof Collection<?> entries) {
            for (Object item : entries) {
                if (!CODE.equals(item) && !(item instanceof Map<?, ?> map && CODE.equals(map.get("code")))) out.add(item);
            }
        }
        out.add(Map.of("code", CODE, "severity", "WARN", "message", "Impact delivery exceeded its byte bound; this is a partial response."));
        return out;
    }

    private static McpFollowUpHint hint(String cursor, int keep, boolean knownPosition) {
        String reason;
        if (cursor != null) reason = "Continue impact with this cursor and all original arguments unchanged.";
        else if (keep == 0) reason = "No rows fit the delivery bound. This response cannot be resumed; use deferred delivery and read_cached_result with a larger byte limit, or narrow the original impact query.";
        else if (!knownPosition) reason = "The page position is inconsistent, so this response cannot be resumed safely. Retry the original impact query with a smaller page.";
        else reason = "All rows in this page were served; no continuation is needed.";
        return new McpFollowUpHint(cursor == null ? "ADJUST_BOUNDS" : "CONTINUE", "impact",
                cursor == null ? Map.of() : Map.of("cursor", cursor), reason, "fh_mcp_response_truncated");
    }

    private McpTruncationMetadata accumulated(McpTruncationMetadata current) {
        int original = current.measuredOriginalSize();
        int dropped = 0;
        Object prior = page.get("truncation");
        if (prior instanceof McpTruncationMetadata metadata) {
            original = metadata.measuredOriginalSize();
            dropped = metadata.droppedResults();
        } else if (prior instanceof Map<?, ?> map) {
            Integer measured = integer(map.get("measuredOriginalSize"));
            Integer withheld = integer(map.get("droppedResults"));
            if (measured != null && withheld != null) {
                original = measured;
                dropped = withheld;
            }
        }
        return new McpTruncationMetadata(current.maxResponseSize(), original, current.returnedSize(),
                current.sizeUnit(), current.reason(), (int) Math.min(Integer.MAX_VALUE, (long) dropped + current.droppedResults()));
    }

    private record Position(int total, int start) {}

    /** Only a nonempty, self-consistent contiguous producer page proves its starting offset. */
    private Position position() {
        if (rows.isEmpty() || !(page.get("pageInfo") instanceof Map<?, ?> info)) return null;
        Integer total = integer(info.get("total"));
        Integer returned = integer(info.get("returned"));
        Integer omitted = integer(info.get("omittedCount"));
        if (total == null || returned == null || omitted == null || returned != size()
                || returned > total || omitted > total - returned) return null;
        int end = total - omitted;
        boolean more = omitted > 0;
        if (!Boolean.valueOf(more).equals(info.get("hasMore"))) return null;
        if (multi(page)) {
            if (!validOrigins()) return null;
            if (more) {
                if (info.get("cursor") == null || !(page.get("continuation") instanceof Map<?, ?> next)
                        || next.get("cursor") == null || next.get("offset") == null
                        || !Boolean.TRUE.equals(next.get("hasMore"))) return null;
            } else if (info.get("cursor") != null || page.get("continuation") != null) {
                return null;
            }
        }
        if (!consistentCursor(info.get("cursor"), end)) return null;
        Object continuation = page.get("continuation");
        if (continuation != null) {
            if (!(continuation instanceof Map<?, ?> next)) return null;
            if (next.containsKey("offset") && !Integer.valueOf(end).equals(integer(next.get("offset")))) return null;
            if (!consistentCursor(next.get("cursor"), end)) return null;
            if (next.containsKey("hasMore") && !Boolean.valueOf(more).equals(next.get("hasMore"))) return null;
        }
        return new Position(total, end - returned);
    }

    private boolean consistentCursor(Object value, int offset) {
        return value == null || cursor(offset).equals(value);
    }

    static boolean multi(Map<?, ?> page) {
        return page.containsKey("origins") || page.containsKey("originCap")
                || page.containsKey("cursorFingerprint") || page.containsKey("diff");
    }

    /** The producer digest survives terminal pages. Validate origin shape even on compacted cache reads. */
    private boolean validOrigins() {
        if (page.containsKey("originArtifactId") || !(page.get("origins") instanceof Collection<?> origins)
                || !(page.get("cursorFingerprint") instanceof String key) || !OriginCursor.validFingerprint(key)) {
            return false;
        }
        var defaults = copy(page.get("origins" + ArrayDefaultsHoister.DEFAULTS_SUFFIX));
        boolean resolved = false;
        for (Object row : origins) {
            if (!(row instanceof Map<?, ?> entry)) return false;
            Object status = entry.containsKey("status") ? entry.get("status") : defaults.get("status");
            if ("RESOLVED".equals(status)) {
                Object id = entry.containsKey("resolvedId") ? entry.get("resolvedId") : defaults.get("resolvedId");
                if (!(id instanceof String text) || text.isBlank()) return false;
                resolved = true;
            }
        }
        return resolved;
    }

    private String cursor(int offset) {
        if (multi(page)) return OriginCursor.encode((String) page.get("cursorFingerprint"), offset);
        return Base64.getEncoder().encodeToString(Integer.toString(offset).getBytes(StandardCharsets.UTF_8));
    }

    private static Integer integer(Object value) {
        if (!(value instanceof Number number)) return null;
        try {
            int exact = new BigDecimal(number.toString()).intValueExact();
            return exact < 0 ? null : exact;
        } catch (ArithmeticException | NumberFormatException ignored) {
            return null;
        }
    }

    private static Map<String, Object> copy(Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) map.forEach((key, item) -> out.put(String.valueOf(key), item));
        return out;
    }
}
