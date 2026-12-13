package io.effective.retrieval.core.runtime.output;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 188 T001 — pass-0 map-order canonicalization policy (research D2/D3/D4, data-model
 * invariants 1–4): order-less runtime map classes are re-emitted sorted by stringified key;
 * every other map's iteration order is preserved verbatim; recursion, null/collision semantics,
 * non-mutation, and idempotence are pinned exactly.
 */
class MapOrderCanonicalizerTest {

    private enum Band { EXACT, INFERRED, HEURISTIC, MANUAL }

    private static List<String> keys(Object node) {
        assertThat(node).isInstanceOf(Map.class);
        List<String> out = new ArrayList<>();
        for (Object k : ((Map<?, ?>) node).keySet()) {
            out.add(String.valueOf(k));
        }
        return out;
    }

    // ---- order-less classes are sorted (deny-list) ----

    @Test
    void sortsHashMapByKey() {
        Map<String, Object> m = new HashMap<>();
        m.put("zeta", 1);
        m.put("alpha", 2);
        m.put("mid", 3);

        Object out = MapOrderCanonicalizer.canonicalize(m);

        assertThat(keys(out)).containsExactly("alpha", "mid", "zeta");
        assertThat(out).isInstanceOf(LinkedHashMap.class);
    }

    @Test
    void sortsMapOfMultiKey() {
        Object out = MapOrderCanonicalizer.canonicalize(Map.of("direction", "out", "artifactId", "a", "offset", 5));

        assertThat(keys(out)).containsExactly("artifactId", "direction", "offset");
    }

    @Test
    void sortsMapCopyOf() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("tableQuoted", false);
        source.put("legacyId", "x");
        source.put("catalogMissing", true);

        Object out = MapOrderCanonicalizer.canonicalize(Map.copyOf(source));

        assertThat(keys(out)).containsExactly("catalogMissing", "legacyId", "tableQuoted");
    }

    @Test
    void sortsMapOfEntriesAndSingleEntryImmutable() {
        Object multi = MapOrderCanonicalizer.canonicalize(
                Map.ofEntries(Map.entry("b", 1), Map.entry("a", 2)));
        Object single = MapOrderCanonicalizer.canonicalize(Map.of("only", 1));

        assertThat(keys(multi)).containsExactly("a", "b");
        assertThat(keys(single)).containsExactly("only");
    }

    @Test
    void sortsConcurrentHashMap() {
        Map<String, Object> m = new ConcurrentHashMap<>();
        m.put("c", 1);
        m.put("a", 2);
        m.put("b", 3);

        assertThat(keys(MapOrderCanonicalizer.canonicalize(m))).containsExactly("a", "b", "c");
    }

    // ---- ordered classes are preserved verbatim ----

    @Test
    void preservesLinkedHashMapInsertionOrder() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("paths", 2);
        m.put("maxHopCount", 3);
        m.put("truncated", false);
        m.put("diagnosticsCount", 0);

        assertThat(keys(MapOrderCanonicalizer.canonicalize(m)))
                .containsExactly("paths", "maxHopCount", "truncated", "diagnosticsCount");
    }

    @Test
    void preservesTreeMapNaturalOrder() {
        TreeMap<String, Object> m = new TreeMap<>();
        m.put("b", 1);
        m.put("a", 2);

        assertThat(keys(MapOrderCanonicalizer.canonicalize(m))).containsExactly("a", "b");
    }

    @Test
    void preservesReverseComparatorTreeMapOrder() {
        TreeMap<String, Object> m = new TreeMap<>(Comparator.reverseOrder());
        m.put("a", 1);
        m.put("b", 2);
        m.put("c", 3);

        assertThat(keys(MapOrderCanonicalizer.canonicalize(m))).containsExactly("c", "b", "a");
    }

    @Test
    void preservesEnumMapOrdinalOrder() {
        EnumMap<Band, Integer> m = new EnumMap<>(Band.class);
        m.put(Band.MANUAL, 1);
        m.put(Band.EXACT, 4);
        m.put(Band.HEURISTIC, 2);

        assertThat(keys(MapOrderCanonicalizer.canonicalize(m)))
                .containsExactly("EXACT", "HEURISTIC", "MANUAL");
    }

    @Test
    void preservesUnmodifiableLinkedHashMapWrapperOrder() {
        Map<String, Integer> backing = new LinkedHashMap<>();
        backing.put("EXACT", 3);
        backing.put("INFERRED", 2);
        backing.put("HEURISTIC", 1);

        Object out = MapOrderCanonicalizer.canonicalize(Collections.unmodifiableMap(backing));

        assertThat(keys(out)).containsExactly("EXACT", "INFERRED", "HEURISTIC");
    }

    // ---- recursion ----

    @Test
    void sortsOrderlessMapNestedUnderOrderedMapAndInsideLists() {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", "ok");
        envelope.put("details", Map.of("nextOffset", 20, "acceptedCount", 10));
        envelope.put("items", List.of(Map.of("z", 1, "a", 2)));

        Object out = MapOrderCanonicalizer.canonicalize(envelope);

        assertThat(keys(out)).containsExactly("status", "details", "items");
        Map<?, ?> outMap = (Map<?, ?>) out;
        assertThat(keys(outMap.get("details"))).containsExactly("acceptedCount", "nextOffset");
        assertThat(keys(((List<?>) outMap.get("items")).get(0))).containsExactly("a", "z");
        assertThat(outMap.get("items")).isInstanceOf(ArrayList.class);
    }

    // ---- key semantics ----

    @Test
    void sortsNonStringKeysByStringifiedKey() {
        Map<Integer, String> m = new HashMap<>();
        m.put(2, "two");
        m.put(10, "ten");

        // "10" < "2" in String order — stringified-key order, consistent with the other passes.
        assertThat(keys(MapOrderCanonicalizer.canonicalize(m))).containsExactly("10", "2");
    }

    @Test
    void nullValueSurvivesAndNullHashMapKeyStringifiesWithoutNpe() {
        Map<String, Object> m = new HashMap<>();
        m.put("b", null);
        m.put(null, "nullKey");
        m.put("a", 1);

        Object out = MapOrderCanonicalizer.canonicalize(m);

        assertThat(keys(out)).containsExactly("a", "b", "null");
        assertThat(((Map<?, ?>) out).get("b")).isNull();
        assertThat(((Map<?, ?>) out).get("null")).isEqualTo("nullKey");
    }

    @Test
    void stringifyCollisionKeepsMapSizeRuleOfExistingPasses() {
        // Two distinct keys with the same stringified form: last-written wins, exactly like the
        // existing hoist/strip passes' String.valueOf + put semantics. Pin: no exception, one entry.
        Map<Object, Object> m = new LinkedHashMap<>();
        m.put(1, "intOne");
        m.put("1", "stringOne");

        Object out = MapOrderCanonicalizer.canonicalize(m);

        assertThat(((Map<?, ?>) out)).hasSize(1);
        assertThat(((Map<?, ?>) out).get("1")).isEqualTo("stringOne");
    }

    @Test
    void stringifyCollisionThroughTheSortedPathCollapsesWithoutCrashing() {
        // Same collision through the ORDER-LESS (sorted) path: equal stringified keys sort as
        // adjacent equals, the later-iterated entry wins on put — no exception, no entry loss
        // beyond the pre-existing collapse rule (post-impl critique PIC-2).
        Map<Object, Object> m = new HashMap<>();
        m.put(1, "intOne");
        m.put("1", "stringOne");
        m.put("a", "alpha");

        Object out = MapOrderCanonicalizer.canonicalize(m);

        assertThat(((Map<?, ?>) out)).hasSize(2);
        assertThat(keys(out)).containsExactly("1", "a");
        assertThat(((Map<?, ?>) out).get("a")).isEqualTo("alpha");
        assertThat(((Map<?, ?>) out).get("1")).isIn("intOne", "stringOne");
    }

    // ---- pass-through and boundary cases ----

    @Test
    void emptyAndSingleEntryMapsPassThroughUnchanged() {
        Object empty = MapOrderCanonicalizer.canonicalize(new HashMap<>());
        Object single = MapOrderCanonicalizer.canonicalize(Map.of("k", "v"));

        assertThat((Map<?, ?>) empty).isEmpty();
        assertThat(keys(single)).containsExactly("k");
    }

    @Test
    void scalarsRecordsAndNullPassThroughAsIs() {
        record Probe(String name) { }
        Probe probe = new Probe("p");

        assertThat(MapOrderCanonicalizer.canonicalize("text")).isEqualTo("text");
        assertThat(MapOrderCanonicalizer.canonicalize(42)).isEqualTo(42);
        assertThat(MapOrderCanonicalizer.canonicalize(false)).isEqualTo(Boolean.FALSE);
        assertThat(MapOrderCanonicalizer.canonicalize(null)).isNull();
        assertThat(MapOrderCanonicalizer.canonicalize(probe)).isSameAs(probe);
    }

    @Test
    void neverMutatesTheInputTree() {
        Map<String, Object> inner = new HashMap<>();
        inner.put("z", 1);
        inner.put("a", 2);
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("second", inner);
        source.put("first", 1);
        List<String> sourceKeysBefore = new ArrayList<>(source.keySet());
        List<String> innerKeysBefore = new ArrayList<>(inner.keySet());

        MapOrderCanonicalizer.canonicalize(source);

        assertThat(new ArrayList<>(source.keySet())).isEqualTo(sourceKeysBefore);
        assertThat(new ArrayList<>(inner.keySet())).isEqualTo(innerKeysBefore);
        assertThat(source.get("second")).isSameAs(inner);
    }

    @Test
    void isIdempotentByteForByte() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("envelopeLast", Map.of("y", 1, "x", 2));
        payload.put("envelopeFirst", "v");

        Object once = MapOrderCanonicalizer.canonicalize(payload);
        Object twice = MapOrderCanonicalizer.canonicalize(once);

        assertThat(ResponseJson.toJsonRaw(twice)).isEqualTo(ResponseJson.toJsonRaw(once));
        assertThat(keys(twice)).containsExactly("envelopeLast", "envelopeFirst");
    }
}
