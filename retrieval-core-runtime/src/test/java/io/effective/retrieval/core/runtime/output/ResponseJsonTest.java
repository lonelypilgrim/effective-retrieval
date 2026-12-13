package io.effective.retrieval.core.runtime.output;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 130 T005 — the shared serializer's Rule 1 (null/empty omission) + compaction + determinism.
 */
class ResponseJsonTest {

    @Test
    void omitsNullEmptyStringEmptyMapEmptyList() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", "java.method:T#m()");
        payload.put("qualifiedName", "");          // empty string → omitted
        payload.put("explanation", null);          // null → omitted
        payload.put("details", new LinkedHashMap<>()); // empty map → omitted
        payload.put("matchedTokens", new ArrayList<>()); // empty list → omitted
        payload.put("rank", 1);

        String json = ResponseJson.toJson(payload);

        assertThat(json).isEqualTo("{\"id\":\"java.method:T#m()\",\"rank\":1}");
    }

    @Test
    void preservesBooleanFalseAndZero() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("truncated", false);
        payload.put("count", 0);

        String json = ResponseJson.toJson(payload);

        assertThat(json).isEqualTo("{\"truncated\":false,\"count\":0}");
    }

    @Test
    void appliesHoistThenStrip() {
        List<Object> data = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("kind", "java.method");
            r.put("id", "x" + i);
            r.put("note", "");          // empty → stripped from every record
            data.add(r);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", data);

        String json = ResponseJson.toJson(payload);

        assertThat(json).contains("\"dataDefaults\":{\"kind\":\"java.method\"}");
        assertThat(json).doesNotContain("\"note\"");
        assertThat(json).doesNotContain("\"kind\":\"java.method\",\"id\":\"x1\""); // kind hoisted out of records
    }

    @Test
    void isCompactNoWhitespace() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("a", 1);
        payload.put("b", Map.of("c", 2));

        String json = ResponseJson.toJson(payload);

        assertThat(json).doesNotContain("\n").doesNotContain(": ").doesNotContain(", ");
    }

    @Test
    void deterministicForEqualInput() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("z", 1);
        a.put("a", 2);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("z", 1);
        b.put("a", 2);

        assertThat(ResponseJson.toJson(a)).isEqualTo(ResponseJson.toJson(b));
        // insertion order preserved (z before a)
        assertThat(ResponseJson.toJson(a)).isEqualTo("{\"z\":1,\"a\":2}");
    }

    @Test
    void rawDoesNotCompact() {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("jsonrpc", "2.0");
        frame.put("error", null); // raw keeps null (frame must not be compacted)

        String json = ResponseJson.toJsonRaw(frame);

        assertThat(json).isEqualTo("{\"jsonrpc\":\"2.0\",\"error\":null}");
    }

    // ---- Feature 188 (pass 0): canonical order for order-less maps, byte identity ----

    @Test
    void orderlessMapsBuiltInDifferentInsertionOrdersSerializeByteIdentical() {
        java.util.HashMap<String, Object> forward = new java.util.HashMap<>();
        forward.put("nextOffset", 20);
        forward.put("acceptedCount", 10);
        forward.put("mode", "strict");
        java.util.HashMap<String, Object> reverse = new java.util.HashMap<>();
        reverse.put("mode", "strict");
        reverse.put("acceptedCount", 10);
        reverse.put("nextOffset", 20);
        Map<String, Object> copyOf = Map.copyOf(forward);

        Map<String, Object> a = new LinkedHashMap<>();
        a.put("details", forward);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("details", reverse);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("details", copyOf);

        String expected = "{\"details\":{\"acceptedCount\":10,\"mode\":\"strict\",\"nextOffset\":20}}";
        assertThat(ResponseJson.toJson(a)).isEqualTo(expected);
        assertThat(ResponseJson.toJson(b)).isEqualTo(expected);
        assertThat(ResponseJson.toJson(c)).isEqualTo(expected);
    }

    @Test
    void envelopeOrderPreservedWhileNestedOrderlessMapIsSorted() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "ok");
        payload.put("params", Map.of("offset", 0, "direction", "out", "artifactId", "x"));
        payload.put("rank", 1);

        assertThat(ResponseJson.toJson(payload)).isEqualTo(
                "{\"status\":\"ok\",\"params\":{\"artifactId\":\"x\",\"direction\":\"out\",\"offset\":0},\"rank\":1}");
    }

    @Test
    void hoistedDefaultsAndElementResiduesInheritCanonicalOrder() {
        List<Object> data = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            // Element maps via Map.copyOf of scrambled insertion orders: per-JVM source order.
            Map<String, Object> source = new LinkedHashMap<>();
            if (i % 2 == 0) {
                source.put("zKind", "java.method");
                source.put("id", "x" + i);
                source.put("aBand", "EXACT");
            } else {
                source.put("aBand", "EXACT");
                source.put("id", "x" + i);
                source.put("zKind", "java.method");
            }
            data.add(Map.copyOf(source));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", data);

        String json = ResponseJson.toJson(payload);

        // Defaults block sorted (aBand before zKind), residues per element are just {"id":...}.
        assertThat(json).isEqualTo(
                "{\"data\":[{\"id\":\"x1\"},{\"id\":\"x2\"},{\"id\":\"x3\"},{\"id\":\"x4\"},"
                        + "{\"id\":\"x5\"},{\"id\":\"x6\"},{\"id\":\"x7\"},{\"id\":\"x8\"}],"
                        + "\"dataDefaults\":{\"aBand\":\"EXACT\",\"zKind\":\"java.method\"}}");
    }

    @Test
    void emptyOrderlessMapAndNullValuesInsideSortedMapsAreStillStripped() {
        java.util.HashMap<String, Object> details = new java.util.HashMap<>();
        details.put("b", null);
        details.put("a", 1);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("emptyDetails", new java.util.HashMap<>());
        payload.put("details", details);

        assertThat(ResponseJson.toJson(payload)).isEqualTo("{\"details\":{\"a\":1}}");
    }

    @Test
    void canonicalizationIsPureReorderSameByteCount() {
        java.util.HashMap<String, Object> orderless = new java.util.HashMap<>();
        orderless.put("zeta", "v1");
        orderless.put("alpha", "v2");
        Map<String, Object> sortedTwin = new LinkedHashMap<>();
        sortedTwin.put("alpha", "v2");
        sortedTwin.put("zeta", "v1");

        Map<String, Object> a = new LinkedHashMap<>();
        a.put("m", orderless);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("m", sortedTwin);

        assertThat(ResponseJson.toJson(a)).hasSameSizeAs(ResponseJson.toJson(b));
        assertThat(ResponseJson.toJson(a)).isEqualTo(ResponseJson.toJson(b));
    }

    // ---- Feature 188: deliberate order is preserved verbatim (US2) ----

    @Test
    void deliberatelyNonAlphabeticalLinkedHashMapRoundTripsVerbatim() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("paths", 2);
        stats.put("maxHopCount", 3);
        stats.put("truncated", false);
        stats.put("diagnosticsCount", 7);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("candidateStats", stats);

        assertThat(ResponseJson.toJson(payload)).isEqualTo(
                "{\"candidateStats\":{\"paths\":2,\"maxHopCount\":3,\"truncated\":false,\"diagnosticsCount\":7}}");
    }

    @Test
    void reverseComparatorTreeMapOrderPreserved() {
        java.util.TreeMap<String, Object> weights = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
        weights.put("alpha", 1);
        weights.put("beta", 2);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("weights", weights);

        assertThat(ResponseJson.toJson(payload)).isEqualTo("{\"weights\":{\"beta\":2,\"alpha\":1}}");
    }

    @Test
    void unmodifiableLinkedHashMapWrapperOrderPreserved() {
        Map<String, Integer> bands = new LinkedHashMap<>();
        bands.put("EXACT", 3);
        bands.put("INFERRED", 2);
        bands.put("HEURISTIC", 1);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("countsByBand", java.util.Collections.unmodifiableMap(bands));

        assertThat(ResponseJson.toJson(payload)).isEqualTo(
                "{\"countsByBand\":{\"EXACT\":3,\"INFERRED\":2,\"HEURISTIC\":1}}");
    }
}
