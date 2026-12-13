package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Packs complete claim evidence while retaining the producer's all-evaluated knowledge. */
final class FactResponseBounder {
    private static final String PARTIAL = "MCP delivery withheld complete claim results. rollup covers all evaluated claims, "
            + "including withheld verdicts; omittedCount counts unevaluated claims only. Resubmit the unchanged original "
            + "claims suffix starting at truncation.nextClaimIndex, relative to this request. Do not sum overlapping "
            + "rollups across retries; aggregate once-delivered verdicts. Combine only matching nonempty generation IDs; "
            + "null or absent IDs make consistency unverifiable, and a changed generation requires a restart.";
    private final McpResponseSizer sizer;
    private final int limit;
    private final int originalSize;

    FactResponseBounder(McpResponseSizer sizer, PluginToolDescriptor descriptor, int originalSize) {
        this.sizer = sizer;
        this.limit = descriptor.maxResponseSize();
        this.originalSize = originalSize;
    }

    Object bound(Map<?, ?> page) {
        if ("error".equals(page.get("status"))) return boundedError(page);
        List<?> rows = validRows(page);
        if (rows == null) return refusal(page, "inconsistent_page", null);
        // N<=50: exhaustive descending search also handles nonmonotone defaults transitions.
        for (int keep = rows.size(); keep > 0; keep--) {
            Map<String, Object> candidate = candidate(page, rows, keep);
            if (fits(candidate)) return candidate;
        }
        return refusal(page, fits(candidate(page, rows, 0)) && !rows.isEmpty()
                ? "first_row_too_large" : "envelope_too_large", rows.size());
    }

    private static List<?> validRows(Map<?, ?> page) {
        if (page.containsKey("status") || !(page.get("results") instanceof List<?> rows) || rows.size() > FactClaim.MAX_CLAIMS_EVALUATED
                || !nonnegative(page.get("omittedCount")) || ((Number) page.get("omittedCount")).longValue() > FactClaim.MAX_CLAIMS_ACCEPTED - rows.size()
                || (((Number) page.get("omittedCount")).longValue() > 0 && rows.size() != FactClaim.MAX_CLAIMS_EVALUATED)
                || !positive(page.get("vocabularyVersion")) || !text(page.get("freshness")) || !text(page.get("caveat"))
                || !generation(page.get("generationId")) || !(page.get("diagnostics") instanceof List<?> diagnostics)
                || diagnostics.stream().anyMatch(d -> !(d instanceof Map<?, ?>))
                || !(page.get("rollup") instanceof Map<?, ?> rollup) || rollup.size() != ClaimVerdict.values().length) return null;
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ClaimVerdict verdict : ClaimVerdict.values()) counts.put(verdict.token(), 0);
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row) || !text(row.get("predicate")) || !(row.get("reason") instanceof String)
                    || !(row.get("verdict") instanceof String verdict) || !counts.containsKey(verdict)
                    || !(row.get("subject") instanceof Map<?, ?> subject) || !text(subject.get("ref"))
                    || !(row.get("evidence") instanceof List<?> evidence) || evidence.isEmpty() || evidence.size() > 3
                    || evidence.stream().anyMatch(e -> !(e instanceof Map<?, ?> m) || !(m.get("structural") instanceof Boolean))) return null;
            counts.merge(verdict, 1, Integer::sum);
        }
        for (var count : counts.entrySet()) {
            Object value = rollup.get(count.getKey());
            if (!nonnegative(value) || ((Number) value).longValue() != count.getValue()) return null;
        }
        return rows;
    }

    private Map<String, Object> candidate(Map<?, ?> page, List<?> rows, int keep) {
        Map<String, Object> out = copy(page);
        out.put("results", List.copyOf(rows.subList(0, keep)));
        List<Object> diagnostics = new ArrayList<>((List<?>) page.get("diagnostics"));
        diagnostics.add(Map.of("code", "check_facts.delivery_truncated", "severity", "warning", "message", PARTIAL));
        out.put("diagnostics", diagnostics);
        out.put("truncated", true);
        return measured(out, "response_too_large", rows.size(), keep, true);
    }

    private Map<String, Object> refusal(Map<?, ?> page, String reason, Integer evaluated) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "check_facts.delivery_refused");
        out.put("truncated", true);
        out.put("caveat", ClaimBatchResult.MANDATORY_CAVEAT);
        String message = "No complete claim result could be delivered; this is not a verdict or an empty fact check. "
                + (evaluated == null ? "Report the inconsistent response. " : "evaluatedRollup retains all evaluated verdict counts. ")
                + "Save the remaining input suffix to a JSON file and run er check-facts --claims <file> --format json; "
                + "at most 50 claims are evaluated per call.";
        out.put("diagnostics", List.of(Map.of("code", "check_facts.delivery_refused", "severity", "warning", "message", message)));
        if (evaluated != null) {
            out.put("evaluatedRollup", page.get("rollup"));
            out.put("omittedCount", page.get("omittedCount"));
        }
        measured(out, reason, evaluated, 0, false);
        for (String key : List.of("vocabularyVersion", "freshness", "generationId")) {
            Object value = page.get(key);
            boolean valid = switch (key) {
                case "vocabularyVersion" -> positive(value);
                case "freshness" -> text(value);
                default -> text(value) && generation(value);
            };
            if (valid) {
                out.put(key, value);
                measured(out, reason, evaluated, 0, false);
                if (!fits(out)) out.remove(key);
            }
        }
        return measured(out, reason, evaluated, 0, false);
    }

    private Map<String, Object> boundedError(Map<?, ?> page) {
        if (!(page.get("diagnostics") instanceof List<?> diagnostics) || diagnostics.size() != 1
                || !(diagnostics.getFirst() instanceof Map<?, ?> diagnostic) || !"error".equals(diagnostic.get("severity")))
            return refusal(page, "inconsistent_page", null);
        Object code = diagnostic.get("code");
        if (!("check_facts.malformed_claim".equals(code) || "check_facts.not_indexed".equals(code)))
            return refusal(page, "inconsistent_page", null);
        String message = "check_facts.not_indexed".equals(code) ? "Index the project before checking facts."
                : "Correct the malformed claims using the check_facts parameters from get_tool_docs; accepted predicates: "
                        + ClaimPredicate.acceptedTokens() + ". maxHops must be an integer from 1 through 10.";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "error");
        out.put("diagnostics", List.of(Map.of("code", code, "severity", "error", "message", message)));
        out.put("truncated", true);
        return measured(out, "envelope_too_large", null, 0, false);
    }

    private Map<String, Object> measured(Map<String, Object> out, String reason, Integer evaluated, int returned, boolean partial) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("maxResponseSize", limit);
        metadata.put("measuredOriginalSize", originalSize);
        metadata.put("returnedSize", 0);
        metadata.put("sizeUnit", McpResponseSizer.SIZE_UNIT);
        metadata.put("reason", reason);
        if (evaluated != null) {
            metadata.put("evaluatedClaims", evaluated);
            metadata.put("returnedClaims", returned);
            metadata.put("droppedResults", evaluated - returned);
        }
        if (partial) metadata.put("nextClaimIndex", returned);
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

    private static boolean text(Object value) { return value instanceof String s && !s.isBlank(); }
    private static boolean generation(Object value) {
        return value == null || (value instanceof String s && s.codePointCount(0, s.length()) <= 128);
    }
    private static boolean positive(Object value) { return nonnegative(value) && ((Number) value).longValue() > 0; }
    private static boolean nonnegative(Object value) {
        return (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
                && ((Number) value).longValue() >= 0;
    }
    private static Map<String, Object> copy(Map<?, ?> page) {
        Map<String, Object> out = new LinkedHashMap<>();
        page.forEach((key, value) -> out.put(String.valueOf(key), value));
        return out;
    }
}
