package io.effective.retrieval.mcp.madd;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 179 (R3 / FR-021/FR-022) — derives {@link ResultStats} from the PARSED compact payload
 * tree using stable, typed field paths per tool family (NOT reflection). Missing paths are omitted
 * (never null-stuffed). NEVER emits an {@code accuracy} field (FR-022) — only
 * {@code confidenceBands}/{@code evidenceCoverage}/{@code candidateStats}/{@code diagnosticRisk}.
 */
public final class ResultStatsExtractor {

    private ResultStatsExtractor() {
    }

    /** Extracts stats from the canonical compact tree {@code root} for {@code toolName}. */
    public static ResultStats extract(String toolName, JsonNode root) {
        if (root == null || !root.isObject()) {
            return ResultStats.empty();
        }
        Map<String, Object> resultCounts = resultCounts(root);
        // A receipt has not delivered the page. Only a complete read may advance this walk.
        if ("get_test_coverage".equals(toolName)) resultCounts.remove("cursor");
        Map<String, Object> confidenceBands = confidenceBands(root);
        Map<String, Object> evidenceCoverage = evidenceCoverage(root);
        Map<String, Object> candidateStats = candidateStats(toolName, root);
        Map<String, Object> diagnosticRisk = diagnosticRisk(root);
        List<Map<String, Object>> diagnostics = diagnostics(root);
        List<Map<String, Object>> hints = hints(root);
        return new ResultStats(
                nullIfEmpty(resultCounts),
                nullIfEmpty(confidenceBands),
                nullIfEmpty(evidenceCoverage),
                nullIfEmpty(candidateStats),
                nullIfEmpty(diagnosticRisk),
                diagnostics.isEmpty() ? null : diagnostics,
                hints.isEmpty() ? null : hints);
    }

    /** {@code pageInfo.total/returned/hasMore/omittedCount/cursor} (search/coverage) or top-level fallbacks. */
    private static Map<String, Object> resultCounts(JsonNode root) {
        Map<String, Object> counts = new LinkedHashMap<>();
        JsonNode page = root.path("pageInfo");
        putInt(counts, "total", firstPresent(page.path("total"), root.path("total")));
        putInt(counts, "returned", firstPresent(page.path("returned"), root.path("returned")));
        putBool(counts, "hasMore", firstPresent(page.path("hasMore"), root.path("hasMore")));
        putInt(counts, "omittedCount", firstPresent(page.path("omittedCount"), root.path("omittedCount")));
        putText(counts, "cursor", firstPresent(page.path("cursor"), root.path("cursor")));
        return counts;
    }

    private static Map<String, Object> confidenceBands(JsonNode root) {
        // search: responseConfidence.countsByBand; others may surface confidence summaries similarly.
        JsonNode bands = root.path("responseConfidence").path("countsByBand");
        if (!bands.isObject()) {
            bands = root.path("confidenceBands");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (bands.isObject()) {
            bands.fields().forEachRemaining(e -> {
                if (e.getValue().isInt() || e.getValue().isLong()) {
                    out.put(e.getKey(), e.getValue().asInt());
                }
            });
        }
        return out;
    }

    private static Map<String, Object> evidenceCoverage(JsonNode root) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode coverage = root.path("evidenceCoverage");
        if (coverage.isObject()) {
            coverage.fields().forEachRemaining(e -> {
                if (e.getValue().isNumber()) {
                    out.put(e.getKey(), e.getValue().numberValue());
                }
            });
        }
        // fix-context testView.coverageGap surfaced as an evidence signal when present.
        JsonNode gap = root.path("testView").path("coverageGap");
        if (gap.isInt() || gap.isLong()) {
            out.put("coverageGap", gap.asInt());
        }
        return out;
    }

    private static Map<String, Object> candidateStats(String toolName, JsonNode root) {
        Map<String, Object> out = new LinkedHashMap<>();
        // Feature 180: assemble_related_context — surface the packet's summary counts + omitted accounting.
        if ("assemble_related_context".equals(toolName)) {
            // Feature 498 omits an empty packet list from the wire; the count it stood for is still a known
            // 0 (the packet is a packet: `omitted` is always served), so the envelope keeps reporting 0.
            boolean packet = root.path("omitted").isObject();
            putListCount(out, "rankedResources", root.path("rankedResources"), packet);
            putListCount(out, "relationshipPaths", root.path("relationshipPaths"), packet);
            putListCount(out, "evidencePacket", root.path("evidencePacket"), packet);
            putListCount(out, "followUpHints", root.path("followUpHints"), packet);
            JsonNode omitted = root.path("omitted");
            if (omitted.isObject()) {
                Map<String, Object> om = new LinkedHashMap<>();
                for (String key : new String[] {"resources", "links", "evidence", "paths"}) {
                    JsonNode v = omitted.path(key);
                    if (v.isNumber()) {
                        om.put(key, v.asInt());
                    }
                }
                if (!om.isEmpty()) {
                    out.put("omitted", om);
                }
            }
            return out;
        }
        // Feature 186: traverse — its wire payload has NO top-level pageInfo/responseConfidence, so the
        // generic resultCounts/confidenceBands paths are degenerate. Surface the path/hop/truncation
        // signal directly from the traverse wire shape (data[].hopCount + top-level truncated +
        // List<String> diagnostics). Insertion order is load-bearing on the emitted bytes (I2/S6) —
        // LinkedHashMap only, never HashMap/Map.of/Map.copyOf.
        if ("traverse".equals(toolName)) {
            JsonNode data = root.path("data");
            int paths = data.isArray() ? data.size() : 0;
            out.put("paths", paths);
            // maxHopCount: max of per-path hopCount. OMIT entirely when paths==0 (no max-of-empty;
            // 179 FR-021 — missing is omitted, never zero-stuffed).
            if (paths > 0) {
                int maxHop = 0;
                boolean sawHop = false;
                // Feature 407: a hop count shared by all but 10% of the paths is hoisted into
                // dataDefaults — read each path with its defaults merged back.
                for (JsonNode p : elements(root, "data")) {
                    JsonNode hop = p.path("hopCount");
                    if (hop.isInt() || hop.isLong()) {
                        maxHop = Math.max(maxHop, hop.asInt());
                        sawHop = true;
                    }
                }
                if (sawHop) {
                    out.put("maxHopCount", maxHop);
                }
            }
            putBool(out, "truncated", root.path("truncated"));
            // FR-011: traverse diagnostics is a List<String>, NOT the [{code,severity,message}] shape the
            // generic diagnostics(...) path expects (which therefore stays INERT/null for traverse). We
            // surface only an honest COUNT here so the envelope discloses "N diagnostics present" without
            // misrepresenting plain strings as coded diagnostics. OMIT when 0.
            JsonNode diag = root.path("diagnostics");
            if (diag.isArray() && diag.size() > 0) {
                out.put("diagnosticsCount", diag.size());
            }
            return out;
        }
        // Feature 191: find_unreferenced — its envelope uses totalMatched/results/nextCursor, NONE of
        // which the generic resultCounts paths read (plan-critique M-4: without this branch nothing is
        // auto-extracted). LinkedHashMap insertion order is load-bearing on the emitted bytes.
        if ("find_unreferenced".equals(toolName)) {
            putInt(out, "totalMatched", root.path("totalMatched"));
            putArraySize(out, "returned", root.path("results"));
            putInt(out, "omittedCount", root.path("omittedCount"));
            putText(out, "nextCursor", root.path("nextCursor"));
            putBool(out, "cleanNegative", root.path("cleanNegative"));
            return out;
        }
        // Feature 193: explain_stack_trace — PC3 pinned accessors over the REAL wire keys only:
        // frames (array → count + per-element status tally), exceptionChain (array → count),
        // recommendation.status (text). LinkedHashMap insertion order is load-bearing on the
        // emitted bytes; per 179 FR-021 the status-count keys are OMITTED when frames is empty
        // (never zero-stuffed).
        if ("explain_stack_trace".equals(toolName)) {
            JsonNode frames = root.path("frames");
            int frameCount = frames.isArray() ? frames.size() : 0;
            out.put("frames", frameCount);
            putArraySize(out, "sections", root.path("exceptionChain"));
            if (frameCount > 0) {
                int exact = 0;
                int ambiguous = 0;
                int classOnly = 0;
                int unmapped = 0;
                for (JsonNode frame : elements(root, "frames")) {
                    switch (frame.path("status").asText("")) {
                        case "exact" -> exact++;
                        case "ambiguous_overload" -> ambiguous++;
                        case "class_only" -> classOnly++;
                        case "unmapped" -> unmapped++;
                        default -> { /* unknown status: disclosed by the four counts not summing */ }
                    }
                }
                out.put("exact", exact);
                out.put("ambiguousOverload", ambiguous);
                out.put("classOnly", classOnly);
                out.put("unmapped", unmapped);
            }
            putText(out, "recommendation", root.path("recommendation").path("status"));
            return out;
        }
        // fix-context: exact serialized byte size + tier omissions.
        JsonNode serialized = root.path("serializedByteSize");
        if (serialized.isNumber()) {
            out.put("serializedByteSize", serialized.asLong());
        }
        JsonNode omitted = root.path("embeddedOmittedByTier");
        if (omitted.isObject()) {
            Map<String, Object> tiers = new LinkedHashMap<>();
            omitted.fields().forEachRemaining(e -> {
                if (e.getValue().isNumber()) {
                    tiers.put(e.getKey(), e.getValue().asInt());
                }
            });
            if (!tiers.isEmpty()) {
                out.put("omittedByTier", tiers);
            }
        }
        return out;
    }

    private static Map<String, Object> diagnosticRisk(JsonNode root) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode risk = root.path("risk").path("overall");
        if (risk.isTextual()) {
            out.put("overall", risk.asText());
        }
        return out;
    }

    private static List<Map<String, Object>> diagnostics(JsonNode root) {
        List<Map<String, Object>> out = new ArrayList<>();
        {
            for (JsonNode d : elements(root, "diagnostics")) {
                Map<String, Object> entry = new LinkedHashMap<>();
                putText(entry, "code", d.path("code"));
                putText(entry, "severity", d.path("severity"));
                putText(entry, "message", d.path("message"));
                if (!entry.isEmpty()) {
                    out.add(entry);
                }
            }
        }
        return out;
    }

    private static List<Map<String, Object>> hints(JsonNode root) {
        List<Map<String, Object>> out = new ArrayList<>();
        {
            for (JsonNode h : elements(root, "refinementHints")) {
                Map<String, Object> entry = new LinkedHashMap<>();
                JsonNode patch = h.path("suggestedPatch");
                if (patch.isObject() && patch.size() > 0) {
                    entry.put("suggestedPatch", toMap(patch));
                }
                putText(entry, "expectedEffect", firstPresent(h.path("expectedEffect"), h.path("description")));
                if (!entry.isEmpty()) {
                    out.add(entry);
                }
            }
        }
        return out;
    }

    /**
     * Feature 407: the elements of the array {@code root[key]} as the schema reconstructs them from the
     * COMPACTED tree this extractor reads — {@code {...keyDefaults, ...element}}, with the keys the hoist
     * policy descends into merged one level further ({@code location = {...d.location, ...element.location}}). The
     * hoister lifts any field shared by all but 10% of an array of 8 or more maps, so a per-element read
     * that skips the merge silently miscounts the majority. Not an array: no elements.
     */
    static List<JsonNode> elements(JsonNode root, String key) {
        JsonNode array = root.path(key);
        if (!array.isArray()) {
            return List.of();
        }
        JsonNode defaults = root.path(key + "Defaults");
        List<JsonNode> out = new ArrayList<>(array.size());
        for (JsonNode element : array) {
            if (!defaults.isObject() || !element.isObject()) {
                out.add(element);
                continue;
            }
            com.fasterxml.jackson.databind.node.ObjectNode merged = defaults.deepCopy();
            element.fields().forEachRemaining(e -> {
                JsonNode inherited = defaults.get(e.getKey());
                // Only the keys the hoister DESCENDS into merge a second level; any other object-valued
                // field is hoisted whole, so a dissenting map is the element's entire value.
                if (inherited != null && inherited.isObject() && e.getValue().isObject()
                        && io.effective.retrieval.core.runtime.output.HoistPolicy.DEFAULT.nestedAllowlist()
                                .containsKey(e.getKey())) {
                    com.fasterxml.jackson.databind.node.ObjectNode nested = inherited.deepCopy();
                    nested.setAll((com.fasterxml.jackson.databind.node.ObjectNode) e.getValue());
                    merged.set(e.getKey(), nested);
                } else {
                    merged.set(e.getKey(), e.getValue());
                }
            });
            out.add(merged);
        }
        return out;
    }

    private static Map<String, Object> toMap(JsonNode node) {
        Map<String, Object> out = new LinkedHashMap<>();
        node.fields().forEachRemaining(e -> out.put(e.getKey(), valueOf(e.getValue())));
        return out;
    }

    private static Object valueOf(JsonNode node) {
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isInt() || node.isLong()) {
            return node.asLong();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isDouble() || node.isFloat()) {
            return node.asDouble();
        }
        if (node.isObject()) {
            return toMap(node);
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            node.forEach(n -> list.add(valueOf(n)));
            return list;
        }
        return null;
    }

    private static JsonNode firstPresent(JsonNode a, JsonNode b) {
        return a != null && !a.isMissingNode() && !a.isNull() ? a : b;
    }

    private static void putInt(Map<String, Object> map, String key, JsonNode node) {
        if (node != null && (node.isInt() || node.isLong())) {
            map.put(key, node.asInt());
        }
    }

    /** A packet list's size; on a packet, an omitted list (feature 498: empty) counts 0. */
    private static void putListCount(Map<String, Object> map, String key, JsonNode node, boolean packet) {
        if (node != null && node.isArray()) {
            map.put(key, node.size());
        } else if (packet && (node == null || node.isMissingNode())) {
            map.put(key, 0);
        }
    }

    /** Feature 180: record an array node's element count under {@code key}. */
    private static void putArraySize(Map<String, Object> map, String key, JsonNode node) {
        if (node != null && node.isArray()) {
            map.put(key, node.size());
        }
    }

    private static void putBool(Map<String, Object> map, String key, JsonNode node) {
        if (node != null && node.isBoolean()) {
            map.put(key, node.asBoolean());
        }
    }

    private static void putText(Map<String, Object> map, String key, JsonNode node) {
        if (node != null && node.isTextual() && !node.asText().isBlank()) {
            map.put(key, node.asText());
        }
    }

    private static Map<String, Object> nullIfEmpty(Map<String, Object> map) {
        return map.isEmpty() ? null : map;
    }
}
