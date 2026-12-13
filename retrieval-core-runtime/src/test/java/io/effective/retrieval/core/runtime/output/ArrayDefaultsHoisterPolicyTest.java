package io.effective.retrieval.core.runtime.output;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 407 (FR-008, FR-009, US2-AS1..AS8) — the hoist-with-exceptions rule and the one nested
 * descent into {@code location}. Every case asserts the exact hoisted map, the exact stripped rows, and
 * the two-level merge-back.
 */
class ArrayDefaultsHoisterPolicyTest {

    private static Map<String, Object> row(int i, String phase, String coord, String precision) {
        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("path", "src/main/java/p/T" + i + ".java");
        loc.put("startLine", i);
        loc.put("endLine", i + 3);
        if (precision != null) {
            loc.put("rangePrecision", precision);
        }
        if (coord != null) {
            loc.put("coordinateSource", coord);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", "java.method:p.T" + i + "#m()");
        m.put("name", "m" + i);
        m.put("location", loc);
        m.put("matchPhase", phase);
        m.put("rank", i);
        return m;
    }

    private static List<Object> rows(int n) {
        List<Object> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(row(i, "EXACT", "PARSER", "EXACT"));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> hoistData(List<Object> data) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", data);
        return (Map<String, Object>) ArrayDefaultsHoister.hoist(payload);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> served(Map<String, Object> out) {
        return (List<Map<String, Object>>) out.get("data");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> defaults(Map<String, Object> out) {
        Object d = out.get("dataDefaults");
        return d == null ? Map.of() : (Map<String, Object>) d;
    }

    /** The FR-008/FR-009 reconstruction, written independently of the production hoister. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mergeBack(Map<String, Object> out) {
        Map<String, Object> d = defaults(out);
        Map<String, Object> dLoc = d.get("location") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> r : served(out)) {
            Map<String, Object> merged = new LinkedHashMap<>();
            d.forEach((k, v) -> {
                if (!k.equals("location")) {
                    merged.put(k, v);
                }
            });
            merged.putAll(r);
            Map<String, Object> loc = new LinkedHashMap<>(dLoc);
            if (r.get("location") instanceof Map<?, ?> rl) {
                loc.putAll((Map<String, Object>) rl);
            }
            if (!loc.isEmpty() || r.containsKey("location")) {
                merged.put("location", loc);
            }
            result.add(merged);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void assertRoundTrips(List<Object> original, Map<String, Object> out) {
        List<Map<String, Object>> merged = mergeBack(out);
        assertThat(merged).hasSize(original.size());
        for (int i = 0; i < original.size(); i++) {
            // order-insensitive deep equality (FR-005's oracle shape)
            assertThat(merged.get(i)).isEqualTo((Map<String, Object>) original.get(i));
        }
    }

    @Test
    void twentyRowsWithTwoDissentersHoistAndTheDissentersKeepTheirValue() {     // US2-AS1
        List<Object> data = rows(20);
        cast(data.get(4)).put("matchPhase", "PROBE");
        cast(data.get(17)).put("matchPhase", "BM25");

        Map<String, Object> out = hoistData(data);

        assertThat(defaults(out)).containsEntry("matchPhase", "EXACT");
        assertThat(served(out).get(4)).containsEntry("matchPhase", "PROBE");
        assertThat(served(out).get(17)).containsEntry("matchPhase", "BM25");
        for (int i = 0; i < 20; i++) {
            if (i != 4 && i != 17) {
                assertThat(served(out).get(i)).doesNotContainKey("matchPhase");
            }
        }
        assertRoundTrips(rows20With(4, "PROBE", 17, "BM25"), out);
    }

    @Test
    void theDistinctValueEarlyExitAdmitsExactlyMaxDissentersPlusOneValues() {
        // Diff-gate fold (Opus r3 test 5): the two dissenters come FIRST, so the modal value is the third
        // distinct value seen. d = 2 allows d + 1 = 3 distinct values; an early exit at `>= d + 1` would
        // stop there and lose a hoist the full count makes.
        List<Object> data = rows(20);
        cast(data.get(0)).put("matchPhase", "PROBE");
        cast(data.get(1)).put("matchPhase", "BM25");

        assertThat(defaults(hoistData(data))).containsEntry("matchPhase", "EXACT");
    }

    @Test
    void twentyRowsWithThreeDissentersDoNotHoist() {                                  // US2-AS2
        List<Object> data = rows(20);
        cast(data.get(1)).put("matchPhase", "PROBE");
        cast(data.get(2)).put("matchPhase", "PROBE");
        cast(data.get(3)).put("matchPhase", "BM25");

        Map<String, Object> out = hoistData(data);

        assertThat(defaults(out)).doesNotContainKey("matchPhase");
        assertThat(served(out)).allSatisfy(r -> assertThat(r).containsKey("matchPhase"));
    }

    @Test
    void tenRowsAllowOneDissenterAndNineRowsAllowNone() {                            // floor(N/10)
        List<Object> ten = rows(10);
        cast(ten.get(9)).put("matchPhase", "BM25");
        assertThat(defaults(hoistData(ten))).containsEntry("matchPhase", "EXACT");

        List<Object> nine = rows(9);
        cast(nine.get(8)).put("matchPhase", "BM25");
        Map<String, Object> out = hoistData(nine);
        assertThat(defaults(out)).doesNotContainKey("matchPhase");
        assertThat(served(out)).allSatisfy(r -> assertThat(r).containsKey("matchPhase"));
    }

    @Test
    void oneRowLackingTheKeyBlocksItsHoist() {                                        // US2-AS3
        List<Object> data = rows(20);
        cast(data.get(6)).remove("matchPhase");

        Map<String, Object> out = hoistData(data);

        assertThat(defaults(out)).doesNotContainKey("matchPhase");
        assertThat(served(out).get(6)).doesNotContainKey("matchPhase");
        assertThat(served(out).get(5)).containsEntry("matchPhase", "EXACT");
    }

    @Test
    @SuppressWarnings("unchecked")
    void nestedLocationHoistsOnlyTheQualifyingPrecisionKey() {                       // US2-AS4
        List<Object> data = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            data.add(row(i, "EXACT", "PARSER", i <= 6 ? "APPROXIMATE" : "EXACT"));
        }
        List<Object> original = deepCopy(data);

        Map<String, Object> out = hoistData(data);

        assertThat((Map<String, Object>) defaults(out).get("location"))
                .containsExactly(Map.entry("coordinateSource", "PARSER"));
        for (Map<String, Object> r : served(out)) {
            Map<String, Object> loc = (Map<String, Object>) r.get("location");
            assertThat(loc).containsKeys("path", "startLine", "endLine", "rangePrecision");
            assertThat(loc).doesNotContainKey("coordinateSource");
        }
        assertRoundTrips(original, out);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pathLinesAndTheWholeLocationAreNeverHoisted() {                             // US2-AS5
        List<Object> data = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            Map<String, Object> r = row(1, "EXACT", "PARSER", "EXACT");   // identical location on all 20
            r.put("id", "java.method:p.T1#m" + i + "()");
            r.put("rank", i);
            data.add(r);
        }
        // 18/20 identical whole-location maps plus two dissenters: the map would qualify as a value.
        cast(cast(data.get(0)).get("location")).put("startLine", 99);
        cast(cast(data.get(1)).get("location")).put("startLine", 98);
        List<Object> original = deepCopy(data);

        Map<String, Object> out = hoistData(data);

        Map<String, Object> d = defaults(out);
        assertThat(d).doesNotContainKeys("id", "name", "qualifiedName");
        assertThat((Map<String, Object>) d.get("location")).doesNotContainKeys("path", "startLine", "endLine");
        assertThat(served(out)).allSatisfy(r -> assertThat((Map<String, Object>) r.get("location"))
                .containsKeys("path", "startLine", "endLine"));
        assertRoundTrips(original, out);
    }

    @Test
    void identityKeysAreNeverHoistedEvenWhenUnanimous() {
        List<Object> data = rows(10);
        for (Object o : data) {
            cast(o).put("name", "same");
            cast(o).put("qualifiedName", "p.Same");
        }
        Map<String, Object> out = hoistData(data);
        assertThat(defaults(out)).doesNotContainKeys("id", "name", "qualifiedName");
        assertThat(served(out)).allSatisfy(r -> assertThat(r).containsEntry("name", "same"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLocationEmptiedByTheHoistRoundTrips() {                                    // US2-AS6
        List<Object> data = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", "java.class:p.T" + i);
            Map<String, Object> loc = new LinkedHashMap<>();
            loc.put("rangePrecision", "UNKNOWN");
            loc.put("coordinateSource", "NONE");
            r.put("location", loc);
            r.put("rank", i);
            data.add(r);
        }
        List<Object> original = deepCopy(data);

        Map<String, Object> out = hoistData(data);

        assertThat((Map<String, Object>) defaults(out).get("location"))
                .containsExactly(Map.entry("rangePrecision", "UNKNOWN"), Map.entry("coordinateSource", "NONE"));
        assertThat(served(out)).allSatisfy(r -> assertThat((Map<String, Object>) r.get("location")).isEmpty());
        // After Rule 1 strips the now-empty location, the merge still rebuilds it.
        Map<String, Object> compacted = cast(ResponseJson.compact(Map.of("data", original)));
        assertRoundTrips(original, compacted);
    }

    @Test
    void theNestedDescentHoistsScalarsOnly() {
        // Diff-gate fold (Codex r1 optional): eight identical non-scalar precision values are not hoisted.
        List<Object> data = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Map<String, Object> location = new LinkedHashMap<>();
            location.put("path", "A" + i + ".java");
            location.put("coordinateSource", List.of("x"));
            location.put("rangePrecision", "DECLARATION");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "r" + i);
            row.put("location", location);
            data.add(row);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", data);
        Map<String, Object> out = cast(ArrayDefaultsHoister.hoist(payload));
        assertThat(out.get("dataDefaults")).isEqualTo(Map.of("location", Map.of("rangePrecision", "DECLARATION")));
    }

    @Test
    void aNestedAllowlistKeyMustAlsoBeNeverHoisted() {
        // Diff-gate fold (Opus O2): a descended key that the generic pass may also hoist WHOLE would be
        // written to <key>Defaults and then overwritten by the nested defaults, losing its other fields.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new HoistPolicy(8, 10, java.util.Set.of("id"),
                        Map.of("location", java.util.Set.of("rangePrecision")), java.util.Set.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("location");
        assertThat(HoistPolicy.DEFAULT.neverHoisted()).containsAll(HoistPolicy.DEFAULT.nestedAllowlist().keySet());
    }

    @Test
    void artifactsArraysAreExempt() {
        List<Object> data = rows(12);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("artifacts", data);
        Map<String, Object> out = cast(ArrayDefaultsHoister.hoist(payload));
        assertThat(out).doesNotContainKey("artifactsDefaults");
        assertThat(out.get("artifacts")).isEqualTo(data);
    }

    @Test
    @SuppressWarnings("unchecked")
    void unchangedBehaviourOutsideThePolicy() {                                       // US2-AS8
        // pre-existing <key>Defaults sibling never overwritten
        Map<String, Object> pre = new LinkedHashMap<>();
        pre.put("data", rows(10));
        pre.put("dataDefaults", Map.of("x", 1));
        assertThat(cast(ArrayDefaultsHoister.hoist(pre)).get("dataDefaults")).isEqualTo(Map.of("x", 1));
        // below 8 rows: untouched
        assertThat(cast(ArrayDefaultsHoister.hoist(Map.of("data", rows(7))))).doesNotContainKey("dataDefaults");
        // primitive arrays: untouched
        assertThat(cast(ArrayDefaultsHoister.hoist(Map.of("data", List.of(1, 2, 3, 4, 5, 6, 7, 8, 9)))))
                .doesNotContainKey("dataDefaults");
        // a nested map other than location is not descended into: every row shares explanation.source but
        // the maps differ as wholes (score), so a descent would hoist `source` and the whole-value rule
        // (unchanged since 130) cannot
        List<Object> data = rows(10);
        int i = 0;
        for (Object o : data) {
            Map<String, Object> explanation = new LinkedHashMap<>();
            explanation.put("source", "BM25");
            explanation.put("score", ++i);
            cast(o).put("explanation", explanation);
        }
        Map<String, Object> out = hoistData(data);
        assertThat(defaults(out)).doesNotContainKey("explanation");
        assertThat(served(out)).allSatisfy(r -> assertThat((Map<String, Object>) r.get("explanation"))
                .containsEntry("source", "BM25"));
        // a location key absent from one row blocks the nested hoist for that key
        List<Object> partial = rows(10);
        cast(cast(partial.get(3)).get("location")).remove("coordinateSource");
        Map<String, Object> pOut = hoistData(partial);
        Object dl = defaults(pOut).get("location");
        assertThat(dl == null || !((Map<String, Object>) dl).containsKey("coordinateSource")).isTrue();
    }

    @Test
    void roundTripPropertyOverMixedPages() {                                          // US2-AS7
        for (int dissent = 0; dissent <= 3; dissent++) {
            List<Object> data = rows(30);
            for (int k = 0; k < dissent; k++) {
                cast(data.get(k * 7)).put("matchPhase", "GRAPH");
                cast(cast(data.get(k * 5 + 1)).get("location")).put("rangePrecision", "APPROXIMATE");
            }
            List<Object> original = deepCopy(data);
            assertRoundTrips(original, hoistData(data));
        }
    }

    @Test
    void theInputIsNotMutated() {
        List<Object> data = rows(20);
        cast(data.get(2)).put("matchPhase", "BM25");
        List<Object> snapshot = deepCopy(data);
        hoistData(data);
        assertThat(data).isEqualTo(snapshot);
    }

    // ---- helpers ----

    private static List<Object> rows20With(int a, String av, int b, String bv) {
        List<Object> d = rows(20);
        cast(d.get(a)).put("matchPhase", av);
        cast(d.get(b)).put("matchPhase", bv);
        return d;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> deepCopy(List<Object> rows) {
        List<Object> out = new ArrayList<>();
        for (Object o : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            ((Map<String, Object>) o).forEach((k, v) ->
                    m.put(k, v instanceof Map<?, ?> nested ? new LinkedHashMap<>((Map<String, Object>) nested) : v));
            out.add(m);
        }
        return out;
    }
}
