package io.effective.retrieval.core.runtime.output;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Feature 188, pass 0 — deterministic key order for served JSON.
 *
 * <p>Re-emits every map whose runtime class is <b>known order-less</b> with entries sorted by
 * {@code String.valueOf(key)} natural order, and preserves every other map's iteration order
 * verbatim. The deny-list of order-less classes is exactly:
 * <ul>
 *   <li>{@link HashMap} and subclasses, EXCLUDING {@link LinkedHashMap} and subclasses
 *       (arbitrary bucket order);</li>
 *   <li>the JDK immutable-map classes produced by {@code Map.of}/{@code Map.copyOf}/
 *       {@code Map.ofEntries} (detected by sentinel class identity — their iteration order is
 *       reseeded per JVM launch via {@code ImmutableCollections.SALT32L}, the 173/181 lesson);</li>
 *   <li>{@link ConcurrentHashMap} and subclasses.</li>
 * </ul>
 * Everything else (LinkedHashMap insertion order, SortedMap comparator order, EnumMap ordinal
 * order, unmodifiable/unknown wrappers) is treated as DELIBERATE order and copied verbatim —
 * see research.md D2 for why a default-sort policy was rejected. If a new order-less class is
 * ever observed in a served path, extend {@link #isOrderless(Map)} (the two-forced-reindex drift
 * comparison is the standing detector — spec FR-001).
 *
 * <p>Runs BEFORE {@link ArrayDefaultsHoister} (which copies maps into LinkedHashMaps and erases
 * the runtime classes this pass keys on). Records/POJOs pass through untouched on purpose: served
 * payload trees flatten records to maps field-by-field, and the two MCP response-layer record
 * exceptions canonicalize at construction instead (research.md D8). Like the other passes, this
 * transform returns fresh {@link LinkedHashMap}/{@link ArrayList} copies with stringified keys and
 * never mutates the input; it is idempotent (its output maps are insertion-ordered) and lossless
 * (same keys/values — serialized byte count is invariant under pure reordering).
 */
public final class MapOrderCanonicalizer {

    /** Sentinel for {@code java.util.ImmutableCollections$MapN} ({@code Map.of()}, multi-entry of/copyOf/ofEntries). */
    private static final Class<?> IMMUTABLE_MAP_N = Map.of().getClass();

    /** Sentinel for {@code java.util.ImmutableCollections$Map1} (single-entry {@code Map.of}/{@code Map.copyOf}). */
    private static final Class<?> IMMUTABLE_MAP_1 = Map.of("k", "v").getClass();

    private MapOrderCanonicalizer() {
    }

    /**
     * Returns an order-canonical copy of {@code node}: order-less maps sorted by stringified key,
     * ordered maps preserved, lists recursed, scalars/records returned as-is.
     */
    public static Object canonicalize(Object node) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : orderedEntries(map)) {
                out.put(String.valueOf(e.getKey()), canonicalize(e.getValue()));
            }
            return out;
        }
        if (node instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object v : list) {
                out.add(canonicalize(v));
            }
            return out;
        }
        return node;
    }

    /** The map's entries in canonical order: sorted by stringified key if order-less, else source order. */
    private static Iterable<? extends Map.Entry<?, ?>> orderedEntries(Map<?, ?> map) {
        if (map.size() < 2 || !isOrderless(map)) {
            return map.entrySet();
        }
        // Sort by stringified key. A TreeMap keyed on the stringified form would lose which
        // ORIGINAL entry wins on a stringify collision, so sort entry views instead and let the
        // caller's put apply the same last-written-wins rule as the existing passes.
        List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
        entries.sort((a, b) -> String.valueOf(a.getKey()).compareTo(String.valueOf(b.getKey())));
        return entries;
    }

    /** True iff the map's runtime class is on the known order-less deny-list (research.md D2/D3). */
    private static boolean isOrderless(Map<?, ?> map) {
        if (map instanceof SortedMap<?, ?> || map instanceof LinkedHashMap<?, ?>) {
            return false;
        }
        Class<?> cls = map.getClass();
        return cls == IMMUTABLE_MAP_N
                || cls == IMMUTABLE_MAP_1
                || map instanceof HashMap<?, ?>
                || map instanceof ConcurrentHashMap<?, ?>;
    }

    /**
     * Convenience for the deny-list policy used by construction-site canonicalizers (research.md
     * D8): an unmodifiable, insertion-ordered copy of {@code source} sorted by stringified key.
     * Returns an empty immutable map for {@code null}/empty input.
     */
    public static Map<String, Object> sortedUnmodifiableCopy(Map<String, ?> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, ?> e : source.entrySet()) {
            sorted.put(String.valueOf(e.getKey()), e.getValue());
        }
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
