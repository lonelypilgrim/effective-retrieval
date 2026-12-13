package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 505 (structural gap G9): resolve_symbol rows carry the artifact's stored
 * {@link SourceLocation} as an additive {@code location} object, the shape search rows use, placed
 * between {@code sourceLocation} and {@code rank}. Every existing key keeps its value and order.
 */
class ResolveSymbolLocationPayloadTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PATH = "src/main/java/com/acme/OrderService.java";

    private static ResolvedRef ref(String id, int rank, SourceLocation location) {
        return new ResolvedRef(id, "java.method", "place", "com.acme.OrderService#place(Order)",
                Confidence.EXACT, List.of(), PATH, location, rank);
    }

    private static ResolvedRef legacyRef(String id, int rank) {
        return new ResolvedRef(id, "java.method", "place", "com.acme.OrderService#place(Order)",
                Confidence.EXACT, List.of(), PATH, rank);
    }

    private static SourceLocation range(int start, int end) {
        return new SourceLocation(PATH, start, end, RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> uniqueRow(ResolvedRef ref) {
        Map<String, Object> payload = ResolveSymbolTool.toPayload(
                ResolveSymbolOutcome.unique(ref, "gen-1", GenerationFreshnessState.CURRENT, List.of()));
        return (Map<String, Object>) payload.get("unique");
    }

    // --- the row shape -------------------------------------------------------------------------

    @Test
    void uniqueRowCarriesTheStoredLocationBetweenSourceLocationAndRank() {
        Map<String, Object> row = uniqueRow(ref("java.method:com.acme.OrderService#place(Order)", 1, range(12, 20)));

        assertThat(row.keySet()).containsExactly("artifactId", "kind", "name", "qualifiedName", "confidence",
                "matchedAttributes", "sourceLocation", "location", "rank");
        assertThat(row.get("sourceLocation")).isEqualTo(PATH);
        assertThat(kv(row.get("location"))).containsExactly("path=" + PATH, "startLine=12", "endLine=20", "rangePrecision=ARTIFACT_RANGE",
                "coordinateSource=PRIMARY_EVIDENCE");
    }

    @Test
    void aSingleLineCoordinateKeepsBothEqualLines() {
        SourceLocation line = new SourceLocation(PATH, 7, 7, RangePrecision.DECLARATION_LINE,
                CoordinateSource.PRIMARY_EVIDENCE);
        assertThat(kv(uniqueRow(ref("java.field:com.acme.OrderService#clock", 1, line)).get("location"))).containsExactly("path=" + PATH, "startLine=7", "endLine=7", "rangePrecision=DECLARATION_LINE",
                "coordinateSource=PRIMARY_EVIDENCE");
    }

    @Test
    void aFileOnlyCoordinateHasNoLineKeys() {
        SourceLocation file = new SourceLocation("docs/orders.md", null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.SOURCE_LOCATION_STRING);
        assertThat(kv(uniqueRow(ref("doc.markdown:docs/orders.md", 1, file)).get("location"))).containsExactly("path=docs/orders.md", "rangePrecision=FILE_ONLY",
                "coordinateSource=SOURCE_LOCATION_STRING");
    }

    @Test
    void anUnknownCoordinateIsPresentAndHonest() {
        SourceLocation unknown = new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        assertThat(kv(uniqueRow(ref("java.class:com.acme.Legacy", 1, unknown)).get("location"))).containsExactly("rangePrecision=UNKNOWN", "coordinateSource=NONE");
    }

    @Test
    void aRefWithoutALocationKeepsTheMergeBaseRowShape() {
        assertThat(uniqueRow(legacyRef("java.class:com.acme.Legacy", 1)).keySet()).containsExactly("artifactId",
                "kind", "name", "qualifiedName", "confidence", "matchedAttributes", "sourceLocation", "rank");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyCandidateRowCarriesItsOwnLocation() {
        Map<String, Object> payload = ResolveSymbolTool.toPayload(ResolveSymbolOutcome.candidates(List.of(
                ref("java.method:com.acme.OrderService#place(Order)", 1, range(12, 20)),
                ref("java.method:com.acme.OrderService#place(Order,int)", 2, range(22, 31))), 0, "gen-1",
                GenerationFreshnessState.CURRENT, List.of()));

        List<Map<String, Object>> rows = (List<Map<String, Object>>) payload.get("candidates");
        assertThat(rows.stream().map(r -> kv(r.get("location"))).toList()).isEqualTo(List.of(
                List.of("path=" + PATH, "startLine=12", "endLine=20", "rangePrecision=ARTIFACT_RANGE",
                        "coordinateSource=PRIMARY_EVIDENCE"),
                List.of("path=" + PATH, "startLine=22", "endLine=31", "rangePrecision=ARTIFACT_RANGE",
                        "coordinateSource=PRIMARY_EVIDENCE")));
        assertThat(rows.stream().map(r -> r.get("rank")).toList()).isEqualTo(List.of(1, 2));
        assertThat(payload.keySet()).containsExactly("candidates", "omittedCount", "truncated", "generationId",
                "freshness", "diagnostics");
    }

    // --- additive: with location removed, the bytes are the merge base's (SC-002) ---------------

    @Test
    void removingLocationGivesTheEightArgumentRefBytesForUniqueAndTwoCandidates() throws Exception {
        String unique = ResponseJson.toJson(ResolveSymbolTool.toPayload(ResolveSymbolOutcome.unique(
                ref("java.class:com.acme.A", 1, range(3, 9)), "gen-1", GenerationFreshnessState.CURRENT, List.of())));
        String legacyUnique = ResponseJson.toJson(ResolveSymbolTool.toPayload(ResolveSymbolOutcome.unique(
                legacyRef("java.class:com.acme.A", 1), "gen-1", GenerationFreshnessState.CURRENT, List.of())));
        assertThat(stripLocation(unique)).isEqualTo(legacyUnique);
        assertThat(unique).isNotEqualTo(legacyUnique);

        String two = ResponseJson.toJson(ResolveSymbolTool.toPayload(candidatesOf(2, true)));
        String legacyTwo = ResponseJson.toJson(ResolveSymbolTool.toPayload(candidatesOf(2, false)));
        assertThat(stripLocation(two)).isEqualTo(legacyTwo);
    }

    // --- hoisting at >= 8 rows (plan D4) --------------------------------------------------------

    @Test
    void nineCandidatesHoistOnlyPrecisionAndSourceAndTheRowsRestoreExactly() throws Exception {
        String json = ResponseJson.toJson(ResolveSymbolTool.toPayload(candidatesOf(9, true)));
        JsonNode root = JSON.readTree(json);

        JsonNode defaults = root.path("candidatesDefaults").path("location");
        assertThat(JSON.convertValue(defaults, Map.class)).isEqualTo(
                Map.of("coordinateSource", "PRIMARY_EVIDENCE", "rangePrecision", "ARTIFACT_RANGE"));
        for (JsonNode row : root.path("candidates")) {
            assertThat(row.path("location").has("path")).isTrue();
            assertThat(row.path("location").has("rangePrecision")).isFalse();
        }
        List<Map<String, Object>> restored = restore(root, "candidates");
        for (int i = 0; i < 9; i++) {
            assertThat(kv(restored.get(i).get("location"))).containsExactly("path=" + PATH, "startLine=" + (10 * i + 1), "endLine=" + (10 * i + 5), "rangePrecision=ARTIFACT_RANGE",
                "coordinateSource=PRIMARY_EVIDENCE");
        }
    }

    @Test
    void nineCandidatesWithoutLocationGiveTheMergeBaseBytesAfterStripping() throws Exception {
        String post = ResponseJson.toJson(ResolveSymbolTool.toPayload(candidatesOf(9, true)));
        String legacy = ResponseJson.toJson(ResolveSymbolTool.toPayload(candidatesOf(9, false)));
        assertThat(stripLocation(post)).isEqualTo(legacy);
    }

    // --- helpers -------------------------------------------------------------------------------

    /** A location map as ordered {@code key=value} strings, so key order is asserted too. */
    private static List<String> kv(Object map) {
        assertThat(map).isInstanceOf(Map.class);
        List<String> out = new ArrayList<>();
        ((Map<?, ?>) map).forEach((k, v) -> out.add(k + "=" + v));
        return out;
    }

    private static ResolveSymbolOutcome candidatesOf(int n, boolean withLocation) {
        List<ResolvedRef> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String id = "java.method:com.acme.OrderService#place" + i + "()";
            rows.add(withLocation ? ref(id, i + 1, range(10 * i + 1, 10 * i + 5)) : legacyRef(id, i + 1));
        }
        return ResolveSymbolOutcome.candidates(rows, 0, "gen-1", GenerationFreshnessState.CURRENT, List.of());
    }

    /**
     * Removes {@code location} from every resolved row and from {@code candidatesDefaults}, dropping an
     * emptied defaults object (spec US2 scenario 1), and re-serializes in the same key order.
     */
    private static String stripLocation(String json) throws Exception {
        ObjectNode root = (ObjectNode) JSON.readTree(json);
        if (root.path("unique").isObject()) {
            ((ObjectNode) root.get("unique")).remove("location");
        }
        if (root.path("candidates").isArray()) {
            for (JsonNode row : root.get("candidates")) {
                ((ObjectNode) row).remove("location");
            }
        }
        if (root.path("candidatesDefaults").isObject()) {
            ObjectNode defaults = (ObjectNode) root.get("candidatesDefaults");
            defaults.remove("location");
            if (defaults.isEmpty()) {
                root.remove("candidatesDefaults");
            }
        }
        return JSON.writeValueAsString(root);
    }

    /** The server-instructions rule: row = {...KDefaults, ...row}; row.location = {...KDefaults.location, ...row.location}. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> restore(JsonNode root, String key) {
        Map<String, Object> defaults = root.has(key + "Defaults")
                ? JSON.convertValue(root.get(key + "Defaults"), LinkedHashMap.class) : Map.of();
        Map<String, Object> defaultLocation = defaults.get("location") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Iterator<JsonNode> it = root.get(key).elements(); it.hasNext(); ) {
            Map<String, Object> raw = JSON.convertValue(it.next(), LinkedHashMap.class);
            Map<String, Object> row = new LinkedHashMap<>(defaults);
            row.putAll(raw);
            Map<String, Object> location = new LinkedHashMap<>();
            Map<String, Object> rawLocation = raw.get("location") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m : Map.of();
            // Canonical key order for the comparison: path, lines, then the hoisted pair.
            for (String k : List.of("path", "startLine", "endLine", "rangePrecision", "coordinateSource")) {
                Object v = rawLocation.containsKey(k) ? rawLocation.get(k) : defaultLocation.get(k);
                if (v != null) {
                    location.put(k, v);
                }
            }
            row.put("location", location);
            out.add(row);
        }
        return out;
    }
}
