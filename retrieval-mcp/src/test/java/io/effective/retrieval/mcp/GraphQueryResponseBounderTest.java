package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GraphQueryResponseBounderTest {
    static final ObjectMapper JSON = McpEntrypointFixture.JSON;
    static final int BOUND = 8192;

    @ParameterizedTest
    @ValueSource(strings = {"nodes", "buckets"})
    void retainsLocallyMaximalWholePrefixAndExactDropCount(String mode) throws Exception {
        Map<String, Object> input = page(mode, 40, 350);
        JsonNode before = JSON.valueToTree(input);
        AtomicInteger calls = new AtomicInteger();
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("query_graph", BOUND, args -> { calls.incrementAndGet(); return input; });
        String text = seam.callText("query_graph", Map.of());
        JsonNode out = JSON.readTree(text);
        int kept = out.path(mode).size();
        assertThat(kept).isBetween(1, 39);
        assertPrefix(out, input);
        assertLocalMax(out, input, BOUND);
        assertSize(text, BOUND);
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(40 - kept);
        assertThat(out.path("truncation").path("measuredOriginalSize").asInt())
                .isEqualTo(bytes(ResponseJson.toJson(input)));
        assertThat(out.path("expansionCount").asInt()).isEqualTo(1234);
        assertThat(out.path("diagnostics").get(0).path("details"))
                .isEqualTo(JSON.valueToTree(Map.of("bound", "maxResponseSize", "droppedResults", 40 - kept)));
        assertThat(out.toString()).doesNotContain("nextCursor", "resultHandle", "max_results");
        assertThat(out.path("diagnostics").toString()).contains("does not provide continuation", "withheld rows");
        assertThat((JsonNode) JSON.valueToTree(input)).isEqualTo(before);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(seam.callText("query_graph", Map.of())).isEqualTo(text);
    }

    @Test
    void previouslyCompletePageDoesNotInventPostureAndKeepsCompletenessAdjacent() throws Exception {
        Map<String, Object> input = page("nodes", 30, 400);
        assertThat(input).doesNotContainKey("completeness");
        JsonNode out = served(input);
        assertThat(out.path("completeness")).isEqualTo(JSON.readTree("""
                {"state":"truncated","bounds":[{"name":"maxResponseSize","limit":8192,"relaxable":false}]}
                """));
        List<String> keys = new ArrayList<>();
        out.fieldNames().forEachRemaining(keys::add);
        assertThat(keys.indexOf("completeness") + 1).isEqualTo(keys.indexOf("nodes"));
        assertThat(out.path("truncated").asBoolean()).isTrue();
    }

    @Test
    void engineBoundsAndCountsRemainSeparateFromDelivery() throws Exception {
        Map<String, Object> input = page("buckets", 40, 350);
        List<Map<String, Object>> bounds = List.of(Map.of("name", "limit", "relaxable", true),
                Map.of("name", "budget", "relaxable", true), Map.of("name", "maxDepth", "relaxable", true));
        List<Map<String, Object>> diagnostics = new ArrayList<>();
        for (String bound : List.of("limit", "budget", "depth")) diagnostics.add(Map.of(
                "code", "graph_query.truncated", "severity", "WARN", "message", "engine " + bound,
                "details", Map.of("bound", bound, "omittedCount", 17, "expansionCount", 1234)));
        input.put("diagnostics", diagnostics);
        input.put("completeness", Map.of("state", "truncated", "bounds", bounds, "posture", "open"));
        input.put("truncated", true);
        JsonNode out = served(input);
        for (int i = 0; i < 3; i++) {
            assertThat(out.path("diagnostics").get(i)).isEqualTo(JSON.valueToTree(diagnostics.get(i)));
            assertThat(out.path("completeness").path("bounds").get(i)).isEqualTo(JSON.valueToTree(bounds.get(i)));
        }
        assertThat(out.path("completeness").path("posture").asText()).isEqualTo("open");
        JsonNode last = out.path("diagnostics").get(3);
        assertThat(last.path("details").has("omittedCount")).isFalse();
        assertThat(last.path("details").path("droppedResults").asInt()).isEqualTo(40 - out.path("buckets").size());
        assertPrefix(out, input);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 8, 9})
    void keepsEveryFittingRowAtHoistBoundary(int count) throws Exception {
        Map<String, Object> input = page("nodes", count + 1, 20);
        rows(input).get(count).put("artifactId", "giant" + "x".repeat(20_000));
        JsonNode out = served(input);
        assertThat(out.path("nodes").size()).isEqualTo(count);
        assertThat(out.has("nodesDefaults")).isEqualTo(count >= 8);
        assertPrefix(out, input);
        assertLocalMax(out, input, BOUND);
    }

    @Test
    void exactUtf8FitPassesAndOneByteLessCuts() throws Exception {
        Map<String, Object> input = page("nodes", 20, 150);
        String expected = ResponseJson.toJson(input);
        int exact = bytes(expected);
        assertThat(exact).isGreaterThan(expected.length());
        assertThat(serveText(input, exact)).isEqualTo(expected);
        String cut = serveText(input, exact - 1);
        assertSize(cut, exact - 1);
        JsonNode out = JSON.readTree(cut);
        assertThat(out.path("nodes").size()).isBetween(1, 19);
        assertPrefix(out, input);
    }

    @Test
    void optionalNullMetadataStillDeliversEvidence() throws Exception {
        Map<String, Object> input = page("nodes", 30, 350);
        rows(input).get(0).put("module", null);
        rows(input).get(0).put("sourceLocation", null);
        Map<String, Object> diagnostic = new LinkedHashMap<>();
        diagnostic.put("code", "producer.note");
        diagnostic.put("severity", null);
        diagnostic.put("message", "preserve me");
        input.put("diagnostics", List.of(diagnostic));
        JsonNode out = served(input);
        assertThat(out.path("nodes").size()).isPositive();
        assertPrefix(out, input);
        assertThat(out.path("diagnostics").get(0).path("message").asText()).isEqualTo("preserve me");
        assertThat(out.path("diagnostics").get(0).has("severity")).isFalse();
    }

    @Test
    void firstIndivisibleRowRefusesWithoutAbsenceOrCursor() throws Exception {
        Map<String, Object> input = page("nodes", 1, 20_000);
        String text = serveText(input, BOUND);
        JsonNode out = JSON.readTree(text);
        assertRefusal(out, "first_row_too_large");
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(1);
        assertThat(out.path("diagnostics").toString()).contains("individual row", "not continuation");
        assertThat(out.path("mode").asText()).isEqualTo("nodes");
        assertThat(out.path("freshness").asText()).isEqualTo("FRESH");
        assertThat(out.path("expansionCount").asInt()).isEqualTo(1234);
        assertSize(text, BOUND);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3})
    void oversizedEnvelopeRefusesWithKnownRowCount(int count) throws Exception {
        Map<String, Object> input = page("buckets", count, 5);
        input.put("diagnostics", List.of(Map.of("code", "producer.note", "severity", "WARN",
                "message", "x".repeat(20_000))));
        JsonNode out = served(input);
        assertRefusal(out, "envelope_too_large");
        assertThat(out.path("truncation").path("droppedResults").asInt(-1)).isEqualTo(count);
        assertThat(out.path("diagnostics").toString()).contains("Shorten echoed", "does not shorten");
    }

    @ParameterizedTest
    @ValueSource(strings = {"mode", "list", "both", "identity", "negative", "diagnostics"})
    void malformedOversizedPageDoesNotGuessCounts(String defect) throws Exception {
        Map<String, Object> input = page("nodes", 40, 350);
        switch (defect) {
            case "mode" -> input.put("mode", "wrong");
            case "list" -> input.put("nodes", "x".repeat(30_000));
            case "both" -> input.put("buckets", List.of(Map.of("key", "other", "count", 1)));
            case "identity" -> rows(input).get(0).remove("artifactId");
            case "negative" -> input.put("expansionCount", -1);
            case "diagnostics" -> input.put("diagnostics", "bad");
            default -> throw new AssertionError(defect);
        }
        JsonNode out = served(input);
        assertRefusal(out, "inconsistent_page");
        assertThat(out.path("truncation").has("droppedResults")).isFalse();
    }

    @Test
    void refusalOmitsOversizedFreshnessButKeepsOtherAvailableMetadata() throws Exception {
        Map<String, Object> input = page("nodes", 1, 20_000);
        input.put("freshness", "x".repeat(30_000));
        JsonNode out = served(input);
        assertRefusal(out, "envelope_too_large");
        assertThat(out.has("freshness")).isFalse();
        assertThat(out.path("mode").asText()).isEqualTo("nodes");
        assertThat(out.path("expansionCount").asInt()).isEqualTo(1234);
    }

    @Test
    void fittingLiteralBaselineAndOtherToolRoutingStayUnchanged() throws Exception {
        Map<String, Object> empty = page("nodes", 0, 0);
        assertThat(serveText(empty, BOUND)).isEqualTo(
                "{\"freshness\":\"FRESH\",\"mode\":\"nodes\",\"expansionCount\":1234,\"truncated\":false}");
        Map<String, Object> input = page("nodes", 40, 350);
        Object expected = new McpResponseTruncator().enforce(MaddSeamTestSupport.descriptor("other_tool", BOUND), input);
        assertThat(expected).isInstanceOf(McpBoundedToolResponse.class);
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("other_tool", BOUND, ignored -> input);
        assertThat(seam.callText("other_tool", Map.of())).isEqualTo(ResponseJson.toJson(expected));
    }

    static Map<String, Object> page(String mode, int count, int padding) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("freshness", "FRESH");
        out.put("mode", mode);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            if (mode.equals("nodes")) {
                row.put("artifactId", "java.class:N%03d".formatted(i) + "界".repeat(padding));
                row.put("kind", "java.class");
                row.put("module", "root");
                row.put("depth", 1);
                row.put("sourceLocation", "src/N" + i + ".java:1");
            } else {
                row.put("key", "manual.t%03d_".formatted(i) + "x".repeat(padding * 3));
                row.put("count", 2L);
            }
            rows.add(row);
        }
        out.put(mode, rows);
        out.put("expansionCount", 1234);
        out.put("truncated", false);
        out.put("diagnostics", List.of());
        return out;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get(page.get("mode"));
    }

    static JsonNode served(Map<String, Object> input) throws Exception { return JSON.readTree(serveText(input, BOUND)); }

    static String serveText(Map<String, Object> input, int bound) throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("query_graph", bound, ignored -> input);
        return seam.callText("query_graph", Map.of());
    }

    static List<JsonNode> expanded(JsonNode out) {
        String key = out.path("mode").asText();
        List<JsonNode> rows = new ArrayList<>();
        for (JsonNode raw : out.path(key)) {
            ObjectNode row = out.path(key + "Defaults").isObject()
                    ? ((ObjectNode) out.get(key + "Defaults")).deepCopy() : JSON.createObjectNode();
            row.setAll((ObjectNode) raw);
            rows.add(row);
        }
        return rows;
    }

    static void assertPrefix(JsonNode out, Map<String, Object> input) throws Exception {
        List<JsonNode> actual = expanded(out);
        List<JsonNode> expected = new ArrayList<>();
        for (Map<String, Object> row : rows(input).subList(0, actual.size()))
            expected.add(JSON.readTree(ResponseJson.toJson(row)));
        assertThat(actual).containsExactlyElementsOf(expected);
    }

    static void assertLocalMax(JsonNode out, Map<String, Object> input, int bound) {
        String mode = (String) input.get("mode");
        int next = out.path(mode).size() + 1;
        if (next > rows(input).size()) return;
        ObjectNode candidate = out.deepCopy();
        candidate.remove(mode + "Defaults");
        candidate.set(mode, JSON.valueToTree(rows(input).subList(0, next)));
        ObjectNode truncation = (ObjectNode) candidate.get("truncation");
        truncation.put("droppedResults", rows(input).size() - next);
        ObjectNode diagnostic = (ObjectNode) candidate.path("diagnostics").get(candidate.path("diagnostics").size() - 1);
        ((ObjectNode) diagnostic.get("details")).put("droppedResults", rows(input).size() - next);
        Map<?, ?> tree;
        for (int i = 0; i < 8; i++) {
            tree = JSON.convertValue(candidate, Map.class);
            truncation.put("returnedSize", bytes(ResponseJson.toJson(tree)));
        }
        tree = JSON.convertValue(candidate, Map.class);
        assertThat(bytes(ResponseJson.toJson(tree))).as("one additional complete row cannot fit").isGreaterThan(bound);
    }

    static void assertSize(String text, int bound) throws Exception {
        JsonNode out = JSON.readTree(text);
        assertThat(bytes(text)).isLessThanOrEqualTo(bound);
        assertThat(out.path("truncation").path("returnedSize").asInt()).isEqualTo(bytes(text));
        assertThat(out.path("truncation").path("maxResponseSize").asInt()).isEqualTo(bound);
        assertThat(out.path("truncation").path("sizeUnit").asText()).isEqualTo("estimated_utf8_bytes");
    }

    static void assertRefusal(JsonNode out, String reason) {
        assertThat(out.path("status").asText()).isEqualTo("query_graph.delivery_refused");
        assertThat(out.path("truncated").asBoolean()).isTrue();
        assertThat(out.path("truncation").path("reason").asText()).isEqualTo(reason);
        assertThat(out.path("diagnostics").toString()).contains("not an empty");
        for (String key : List.of("nodes", "buckets", "nextCursor", "resultHandle", "completeness"))
            assertThat(out.has(key)).as(key).isFalse();
    }

    static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
}
