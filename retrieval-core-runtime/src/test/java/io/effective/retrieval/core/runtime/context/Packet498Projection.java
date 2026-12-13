package io.effective.retrieval.core.runtime.context;

import com.fasterxml.jackson.core.type.TypeReference;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 498 (plan D7) — the ENUMERATED wire delta of FR-001–FR-003, applied to a historical
 * (pre-498) {@code assemble_related_context} packet so its frozen bytes can still be an oracle:
 * <ol>
 *   <li>{@code rankedResources[].rankEvidence[].value} is dropped (FR-001);</li>
 *   <li>at every packet-RECORD position, a null / {@code ""} / {@code []} / {@code {}} component is dropped,
 *       except {@code generationId} (feature 433) and the four components whose narrower {@code NON_NULL}
 *       rule keeps an empty value (FR-002);</li>
 *   <li>the four map components are re-compacted exactly as {@link ResponseJson#compact} compacts a tool
 *       payload, and dropped when that leaves nothing (FR-003).</li>
 * </ol>
 * Nothing else is touched: a historical oracle that differs from today's bytes by anything outside this
 * list still fails. Shared with {@code retrieval-tests} through the core-runtime test-jar.
 */
public final class Packet498Projection {

    private static final Set<String> NULL_ONLY = Set.of("completeness", "precision", "omittedSurfaces", "snippet");

    private Packet498Projection() {
    }

    /** Projects one historical packet's JSON to the 498 wire, serialized the way the server serializes. */
    public static String apply(String historicalPacketJson) {
        try {
            Map<String, Object> packet = ResponseJson.mapper().readValue(historicalPacketJson,
                    new TypeReference<LinkedHashMap<String, Object>>() { });
            return ResponseJson.mapper().writeValueAsString(packet(packet));
        } catch (Exception e) {
            throw new IllegalStateException("not a packet: " + e.getMessage(), e);
        }
    }

    static Map<String, Object> packet(Map<String, Object> p) {
        Map<String, Object> out = record(p, Set.of("generationId"));
        mapEach(out, "rankedResources", Packet498Projection::resource);
        mapEach(out, "evidencePacket", r -> record(r, Set.of()));
        mapEach(out, "relationshipPaths", Packet498Projection::path);
        mapEach(out, "followUpHints", Packet498Projection::hint);
        mapEach(out, "uncertainty", r -> record(r, Set.of()));
        mapEach(out, "diagnostics", r -> record(r, Set.of()));
        mapOne(out, "summary", s -> {
            Map<String, Object> r = new LinkedHashMap<>(s);
            compactComponent(r, "llm");
            return record(r, Set.of());
        });
        mapOne(out, "omitted", r -> record(r, Set.of()));
        return out;
    }

    private static Map<String, Object> resource(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>(r);
        compactComponent(out, "changeSurface");
        out = record(out, Set.of());
        mapEach(out, "rankEvidence", f -> {
            Map<String, Object> g = new LinkedHashMap<>(f);
            g.remove("value");
            return record(g, Set.of());
        });
        mapEach(out, "followUpHandles", Packet498Projection::hint);
        return out;
    }

    private static Map<String, Object> path(Map<String, Object> p) {
        Map<String, Object> out = new LinkedHashMap<>(p);
        compactComponent(out, "confidenceMix");
        out = record(out, Set.of());
        mapEach(out, "path", h -> record(h, Set.of()));
        return out;
    }

    private static Map<String, Object> hint(Map<String, Object> h) {
        Map<String, Object> out = new LinkedHashMap<>(h);
        compactComponent(out, "arguments");
        return record(out, Set.of());
    }

    /** Drop null/empty components of ONE record, in place order; never recurses (records are not maps). */
    private static Map<String, Object> record(Map<String, Object> r, Set<String> keep) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : r.entrySet()) {
            Object v = e.getValue();
            boolean empty = NULL_ONLY.contains(e.getKey()) ? v == null : isEmpty(v);
            if (keep.contains(e.getKey()) || !empty) {
                out.put(e.getKey(), v);
            }
        }
        return out;
    }

    private static void compactComponent(Map<String, Object> r, String key) {
        if (r.containsKey(key) && r.get(key) != null) {
            r.put(key, ResponseJson.compact(r.get(key)));
        }
    }

    private static boolean isEmpty(Object v) {
        return v == null || (v instanceof String s && s.isEmpty()) || (v instanceof List<?> l && l.isEmpty())
                || (v instanceof Map<?, ?> m && m.isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static void mapEach(Map<String, Object> r, String key,
            java.util.function.UnaryOperator<Map<String, Object>> f) {
        if (r.get(key) instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object o : list) {
                out.add(o instanceof Map<?, ?> m ? f.apply((Map<String, Object>) m) : o);
            }
            r.put(key, out);
        }
    }

    @SuppressWarnings("unchecked")
    private static void mapOne(Map<String, Object> r, String key,
            java.util.function.UnaryOperator<Map<String, Object>> f) {
        if (r.get(key) instanceof Map<?, ?> m) {
            r.put(key, f.apply((Map<String, Object>) m));
        }
    }
}
