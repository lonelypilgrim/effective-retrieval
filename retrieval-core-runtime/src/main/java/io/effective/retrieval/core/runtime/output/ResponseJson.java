package io.effective.retrieval.core.runtime.output;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 130 — the single shared strict-JSON serialization layer for BOTH the CLI and MCP
 * tool/command payloads (FR-008, FR-009, FR-018).
 *
 * <p>Applies three lossless passes to the payload tree before serialization:
 * <ul>
 *   <li><b>Pass 0</b> ({@link MapOrderCanonicalizer}, Feature 188): emit order-less maps
 *       (HashMap / {@code Map.of}/{@code Map.copyOf} / ConcurrentHashMap) sorted by stringified
 *       key; preserve deliberate (LinkedHashMap/SortedMap/other) iteration order verbatim. Must
 *       run FIRST — the later passes copy maps into LinkedHashMaps and erase the runtime classes
 *       this pass keys on.</li>
 *   <li><b>Rule 3</b> ({@link ArrayDefaultsHoister}, policy {@link HoistPolicy#DEFAULT}): hoist
 *       fields shared by all but {@code floor(N/10)} elements of an array of ≥ 8 maps into a sibling
 *       {@code <key>Defaults} block (dissenting elements keep their own value), plus
 *       {@code location.coordinateSource}/{@code location.rangePrecision} under
 *       {@code <key>Defaults.location} (feature 407). Reconstruction is two levels:
 *       {@code row = {...d, ...row}; row.location = {...d.location, ...row.location}}. Runs before
 *       Rule 1, so a {@code location} emptied by the hoist is then omitted.</li>
 *   <li><b>Rule 1</b> ({@link #stripEmpties}): omit {@code null}, empty {@code ""}, empty
 *       {@code {}}, and empty {@code []} — consumers treat {@code absent ≡ null ≡ empty}.</li>
 * </ul>
 *
 * <p>The passes are applied <b>only to the tool/command payload</b>, never to the MCP JSON-RPC
 * transport frame (T017 review gate C2). The mapper is compact (no pretty printer) and preserves
 * {@link LinkedHashMap} insertion order, so equal input yields byte-identical output for both
 * surfaces (extends the 126 D2 guarantee).
 */
public final class ResponseJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ResponseJson() {
    }

    /** The compact mapper, for callers that need byte-size measurement consistent with output. */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /**
     * Applies pass 0 (map-order canonicalization), then Rule 3, then Rule 1 to {@code payload} and
     * returns the compacted tree (fresh copies; input untouched). Exposed for testing and for size
     * measurement.
     */
    public static Object compact(Object payload) {
        return stripEmpties(ArrayDefaultsHoister.hoist(MapOrderCanonicalizer.canonicalize(payload)));
    }

    /** Compacts and serializes {@code payload} to one compact JSON string. */
    public static String toJson(Object payload) {
        try {
            return MAPPER.writeValueAsString(compact(payload));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Response JSON serialization failed: " + ex.getMessage(), ex);
        }
    }

    /** Serializes {@code payload} (already a frame/sub-object) WITHOUT compaction. Used for the MCP frame. */
    public static String toJsonRaw(Object payload) {
        try {
            return MAPPER.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Response JSON serialization failed: " + ex.getMessage(), ex);
        }
    }

    /**
     * Rule 1 — return a copy of the tree with {@code null}/empty-{@code ""}/empty-{@code {}}/
     * empty-{@code []} entries omitted. Booleans and numbers (including {@code false}/{@code 0}) are
     * preserved. Applied after the hoist so emptied records serialize minimally.
     */
    @SuppressWarnings("unchecked")
    static Object stripEmpties(Object node) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object stripped = stripEmpties(e.getValue());
                if (!ArrayDefaultsHoister.isEmptyValue(stripped)) {
                    out.put(String.valueOf(e.getKey()), stripped);
                }
            }
            return out;
        }
        if (node instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object v : list) {
                out.add(stripEmpties(v));
            }
            return out;
        }
        return node;
    }
}
