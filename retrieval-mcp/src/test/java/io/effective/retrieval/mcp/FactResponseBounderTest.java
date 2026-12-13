package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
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

/** Transport rules over canonical producer maps; the real producer chain lives in the served test. */
class FactResponseBounderTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final int BOUND = 8192;

    @Test
    void keepsOriginalEvaluatedRollupAndUnevaluatedCountWithExactPrefixAndSize() throws Exception {
        Map<String, Object> input = page(50, 80);
        input.put("omittedCount", 10);
        JsonNode before = JSON.valueToTree(input);
        AtomicInteger calls = new AtomicInteger();
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("check_facts", BOUND, args -> { calls.incrementAndGet(); return input; });
        String text = seam.callText("check_facts", Map.of());
        JsonNode out = JSON.readTree(text);
        int kept = out.path("results").size();
        assertThat(kept).isBetween(1, 49);
        assertPrefix(out, input);
        assertThat(expanded(out, "results")).filteredOn(row -> row.has("posture"))
                .extracting(row -> row.path("posture").asText()).contains("open", "closed");
        assertMaximal(out, input, BOUND);
        assertSize(text, BOUND);
        assertThat(out.path("rollup")).isEqualTo(json(input.get("rollup")));
        assertThat(out.path("omittedCount").asInt()).isEqualTo(10);
        assertThat(out.path("truncated").asBoolean()).isTrue();
        assertThat(out.path("truncation").path("evaluatedClaims").asInt()).isEqualTo(50);
        assertThat(out.path("truncation").path("returnedClaims").asInt()).isEqualTo(kept);
        assertThat(out.path("truncation").path("nextClaimIndex").asInt()).isEqualTo(kept);
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(50 - kept);
        assertThat(out.path("truncation").path("measuredOriginalSize").asInt()).isEqualTo(bytes(ResponseJson.toJson(input)));
        assertThat(out.path("caveat").asText()).isEqualTo(ClaimBatchResult.MANDATORY_CAVEAT);
        assertThat(out.path("diagnostics").toString()).contains("rollup", "omittedCount", "nextClaimIndex", "generation", "nonempty");
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
        assertThat(json(input)).isEqualTo(before);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(seam.callText("check_facts", Map.of())).isEqualTo(text);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void exhaustiveSearchCrossesANonmonotoneDissenterBoundary() throws Exception {
        Map<String, Object> input = page(11, 0);
        for (int i = 0; i < 11; i++) rows(input).get(i).put("reason", i == 8 ? "d".repeat(1800) : "m".repeat(1800));
        rows(input).get(10).put("reason", "giant" + "x".repeat(20_000));
        JsonNode out = served(input);
        assertThat(out.path("results").size()).isEqualTo(10);
        assertThat(candidateBytes(out, input, 9)).isGreaterThan(BOUND);
        assertThat(candidateBytes(out, input, 10)).isLessThanOrEqualTo(BOUND);
        assertPrefix(out, input);
        assertMaximal(out, input, BOUND);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 8, 9})
    void wholeValueDefaultsPreserveDuplicatePositionsAndEmptyWitnesses(int count) throws Exception {
        Map<String, Object> input = page(count + 1, 0);
        Map<String, Object> repeated = new LinkedHashMap<>(rows(input).get(0));
        repeated.put("witnesses", List.of());
        for (int i = 0; i < count; i++) rows(input).set(i, new LinkedHashMap<>(repeated));
        rows(input).get(count).put("reason", "giant" + "x".repeat(20_000));
        refreshRollup(input);
        JsonNode out = served(input);
        assertThat(out.path("results").size()).isEqualTo(count);
        assertThat(out.has("resultsDefaults")).isEqualTo(count >= 8);
        if (count >= 8) {
            assertThat(out.path("resultsDefaults").has("subject")).isTrue();
            assertThat(out.path("resultsDefaults").has("evidence")).isTrue();
            assertThat(out.path("results").get(0).size()).isZero();
        }
        assertThat(out.path("resultsDefaults").has("witnesses")).isFalse();
        for (JsonNode row : out.path("results")) assertThat(row.has("witnesses")).isFalse();
        assertPrefix(out, input);
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
    }

    @Test
    void exactUtf8FitPassesAndOneByteBelowCuts() throws Exception {
        Map<String, Object> input = page(20, 170);
        String original = ResponseJson.toJson(input);
        int bound = bytes(original);
        assertThat(bound).isGreaterThan(original.length());
        assertThat(serveText(input, bound)).isEqualTo(original);
        String text = serveText(input, bound - 1);
        JsonNode out = JSON.readTree(text);
        assertThat(out.path("results").size()).isBetween(1, 19);
        assertSize(text, bound - 1);
        assertPrefix(out, input);
        assertMaximal(out, input, bound - 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "absent", "empty"})
    void missingGenerationIsExplicitlyUnverifiable(String kind) throws Exception {
        Map<String, Object> input = page(30, 180);
        if (kind.equals("absent")) input.remove("generationId");
        else input.put("generationId", kind.equals("null") ? null : "");
        rows(input).get(0).put("reason", "");
        JsonNode out = served(input);
        assertThat(out.path("results").size()).isPositive();
        assertThat(out.has("generationId")).isFalse();
        assertThat(out.path("diagnostics").toString()).contains("unverifiable", "generation");
        assertPrefix(out, input);
    }

    @Test
    void validRefusalRetainsKnownRefutationsUnderDistinctRollup() throws Exception {
        Map<String, Object> input = page(2, 0);
        rows(input).get(0).put("reason", "giant" + "界".repeat(10_000));
        for (int bound : List.of(BOUND, 2048)) {
            String text = serveText(input, bound);
            JsonNode out = JSON.readTree(text);
            assertRefusal(out, "first_row_too_large");
            assertThat(out.path("evaluatedRollup")).isEqualTo(json(input.get("rollup")));
            assertThat(out.path("evaluatedRollup").path("refuted").asInt()).isEqualTo(1);
            assertThat(out.path("omittedCount").asInt()).isZero();
            assertThat(out.path("truncation").path("evaluatedClaims").asInt()).isEqualTo(2);
            assertThat(out.path("truncation").path("returnedClaims").asInt(-1)).isZero();
            assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(2);
            assertThat(out.path("diagnostics").toString()).contains("check-facts", "--claims", "--format json", "50");
            assertThat(FactResponseSchemaTest.matches(out)).isTrue();
            assertSize(text, bound);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3})
    void oversizedSyntheticEnvelopeRetainsValidCountsWithoutClaimingSuccess(int count) throws Exception {
        Map<String, Object> input = page(count, 0);
        input.put("caveat", "x".repeat(20_000));
        JsonNode out = served(input);
        assertRefusal(out, "envelope_too_large");
        assertThat(out.path("evaluatedRollup")).isEqualTo(json(input.get("rollup")));
        assertThat(out.path("truncation").path("droppedResults").asInt(-1)).isEqualTo(count);
        assertThat(out.path("caveat").asText()).contains("Structural", "not a statement");
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"negative", "fractional", "overflow", "total", "short-capped", "too-many", "rollup", "verdict", "row", "generation"})
    void inconsistentPagesNeverInventCountsOrPositions(String defect) throws Exception {
        Map<String, Object> input = page(50, 200);
        switch (defect) {
            case "negative" -> input.put("omittedCount", -1);
            case "fractional" -> input.put("omittedCount", 1.5);
            case "overflow" -> input.put("omittedCount", Long.MAX_VALUE);
            case "total" -> input.put("omittedCount", 451);
            case "short-capped" -> { input.put("results", new ArrayList<>(rows(input).subList(0, 49))); input.put("omittedCount", 1); refreshRollup(input); }
            case "too-many" -> { rows(input).add(rows(input).get(0)); refreshRollup(input); }
            case "rollup" -> input.put("rollup", Map.of("confirmed", 50));
            case "verdict" -> rows(input).get(0).put("verdict", "unknown");
            case "row" -> input.put("results", List.of("x".repeat(20_000)));
            case "generation" -> input.put("generationId", "g".repeat(129));
            default -> throw new AssertionError(defect);
        }
        JsonNode out = served(input);
        assertRefusal(out, "inconsistent_page");
        assertThat(out.has("evaluatedRollup")).isFalse();
        assertThat(out.has("omittedCount")).isFalse();
        for (String field : List.of("evaluatedClaims", "returnedClaims", "droppedResults", "nextClaimIndex"))
            assertThat(out.path("truncation").has(field)).as(field).isFalse();
    }

    @Test
    void producerDiagnosticsSurviveSharedDefaults() throws Exception {
        Map<String, Object> input = page(30, 180);
        List<Map<String, Object>> notes = new ArrayList<>();
        for (int i = 0; i < 10; i++) notes.add(Map.of("code", "producer.note", "severity", "warning", "message", "note " + i));
        input.put("diagnostics", notes);
        JsonNode out = served(input);
        assertThat(out.has("diagnosticsDefaults")).isTrue();
        assertThat(expanded(out, "diagnostics").subList(0, 10)).isEqualTo(notes.stream().map(FactResponseBounderTest::json).toList());
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"auto", "defer", "direct"})
    void unsupportedDeliveryPoliciesKeepValidationRejectionWithoutInvokingHandler(String policy) throws Exception {
        Map<String, Object> input = page(30, 180);
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        AtomicInteger calls = new AtomicInteger();
        seam.register("check_facts", BOUND, args -> { calls.incrementAndGet(); return input; });
        JsonNode out = seam.call("check_facts", Map.of("deliveryPolicy", policy));
        assertThat(out.path("error").asText()).isEqualTo("invalid_parameters");
        assertThat(out.path("tool").asText()).isEqualTo("check_facts");
        assertThat(out.path("message").asText()).isEqualTo("unknown parameter 'deliveryPolicy'; allowed: claims, responseFormat.");
        assertThat(out.has("resultHandle")).isFalse();
        assertThat(out.has("nextCursor")).isFalse();
        assertThat(calls.get()).isZero();
    }

    @Test
    void fullSerializationFallbackAndOtherToolsRetainExistingCarrier() {
        Map<String, Object> input = page(50, 200);
        McpResponseTruncator truncator = new McpResponseTruncator();
        assertThat(truncator.enforce(MaddSeamTestSupport.descriptor("legacy", BOUND), input)).isInstanceOf(McpBoundedToolResponse.class);
        input.put("zzzUnserializable", new Object());
        McpResponseSizer sizer = new McpResponseSizer();
        assertThat(sizer.estimate(input, BOUND).exceededLimit()).isTrue();
        assertThat(sizer.estimate(input).serializationFallback()).isTrue();
        assertThat(truncator.enforce(MaddSeamTestSupport.descriptor("check_facts", BOUND), input)).isInstanceOf(McpBoundedToolResponse.class);
    }

    @Test
    void oversizedNotIndexedErrorIsSyntheticAndKeepsItsFixedCode() throws Exception {
        Map<String, Object> input = Map.of("status", "error", "diagnostics", List.of(Map.of(
                "code", "check_facts.not_indexed", "severity", "error", "message", "x".repeat(20_000))));
        String text = serveText(input, BOUND);
        JsonNode out = JSON.readTree(text);
        assertThat(out.path("status").asText()).isEqualTo("error");
        assertThat(out.path("diagnostics").get(0).path("code").asText()).isEqualTo("check_facts.not_indexed");
        assertThat(out.path("diagnostics").get(0).path("message").asText()).isEqualTo("Index the project before checking facts.");
        assertThat(out.has("rollup")).isFalse();
        assertThat(out.path("truncation").has("droppedResults")).isFalse();
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
        assertSize(text, BOUND);
    }

    static Map<String, Object> page(int count, int padding) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String verdict = ClaimVerdict.values()[i % ClaimVerdict.values().length].token();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("predicate", "has-kind"); row.put("verdict", verdict);
            if (verdict.equals("not-in-graph")) row.put("posture", (i / ClaimVerdict.values().length) % 2 == 0 ? "open" : "closed");
            row.put("witnesses", List.of("witness:" + i));
            row.put("evidence", List.of(Map.of("structural", false, "producer", "fixture", "sourcePath", "src/T" + i + ".java", "lineStart", 2, "lineEnd", 8)));
            row.put("reason", "reason:" + i + "界".repeat(padding));
            row.put("subject", Map.of("ref", "ref:" + i, "resolution", "EXACT", "candidatesTotal", 1, "resolvedId", "class:" + i));
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("vocabularyVersion", 1); out.put("freshness", "FRESH"); out.put("generationId", "generation-1");
        out.put("diagnostics", List.of()); out.put("results", rows); out.put("omittedCount", 0);
        out.put("caveat", ClaimBatchResult.MANDATORY_CAVEAT); refreshRollup(out);
        return out;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(Map<String, Object> input) { return (List<Map<String, Object>>) input.get("results"); }

    static void refreshRollup(Map<String, Object> input) {
        Map<String, Integer> rollup = new LinkedHashMap<>();
        for (ClaimVerdict v : ClaimVerdict.values()) rollup.put(v.token(), 0);
        for (Map<String, Object> row : rows(input)) rollup.merge((String) row.get("verdict"), 1, Integer::sum);
        input.put("rollup", rollup);
    }

    static String serveText(Map<String, Object> input, int bound) throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("check_facts", bound, args -> input);
        return seam.callText("check_facts", Map.of());
    }

    static JsonNode served(Map<String, Object> input) throws Exception { return JSON.readTree(serveText(input, BOUND)); }
    static JsonNode json(Object input) { return JSON.valueToTree(input); }
    static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }

    static List<JsonNode> expanded(JsonNode out, String key) {
        List<JsonNode> values = new ArrayList<>();
        for (JsonNode row : out.path(key)) {
            ObjectNode value = JSON.createObjectNode();
            if (out.path(key + "Defaults").isObject()) value.setAll((ObjectNode) out.path(key + "Defaults"));
            value.setAll((ObjectNode) row);
            values.add(value);
        }
        return values;
    }

    static void assertPrefix(JsonNode out, Map<String, Object> producer) throws Exception {
        int count = out.path("results").size();
        assertThat(count).isPositive();
        List<JsonNode> expected = new ArrayList<>();
        for (Map<String, Object> row : rows(producer).subList(0, count)) expected.add(JSON.readTree(ResponseJson.toJson(row)));
        assertThat(expanded(out, "results")).containsExactlyElementsOf(expected);
    }

    static void assertSize(String text, int bound) throws Exception {
        JsonNode out = JSON.readTree(text);
        assertThat(bytes(text)).isLessThanOrEqualTo(bound);
        assertThat(out.path("truncation").path("returnedSize").asInt()).isEqualTo(bytes(text));
        assertThat(out.path("truncation").path("maxResponseSize").asInt()).isEqualTo(bound);
        assertThat(out.path("truncation").path("sizeUnit").asText()).isEqualTo("estimated_utf8_bytes");
    }

    static void assertRefusal(JsonNode out, String reason) {
        assertThat(out.path("status").asText()).isEqualTo("check_facts.delivery_refused");
        assertThat(out.path("truncated").asBoolean()).isTrue();
        assertThat(out.path("truncation").path("reason").asText()).isEqualTo(reason);
        assertThat(out.path("diagnostics").get(0).path("code").asText()).isEqualTo("check_facts.delivery_refused");
        for (String key : List.of("results", "rollup", "nextClaimIndex", "nextCursor", "resultHandle")) assertThat(out.has(key)).as(key).isFalse();
        assertThat(out.path("truncation").has("nextClaimIndex")).isFalse();
    }

    static void assertMaximal(JsonNode out, Map<String, Object> input, int bound) throws Exception {
        for (int k = out.path("results").size() + 1; k <= rows(input).size(); k++)
            assertThat(candidateBytes(out, input, k)).as("larger prefix %s", k).isGreaterThan(bound);
    }

    @SuppressWarnings("unchecked")
    static int candidateBytes(JsonNode out, Map<String, Object> input, int keep) throws Exception {
        Map<String, Object> candidate = new LinkedHashMap<>(input);
        candidate.put("results", new ArrayList<>(rows(input).subList(0, keep)));
        List<Object> diagnostics = new ArrayList<>((List<?>) input.get("diagnostics"));
        List<JsonNode> delivered = expanded(out, "diagnostics");
        diagnostics.add(JSON.convertValue(delivered.getLast(), Map.class));
        candidate.put("diagnostics", diagnostics); candidate.put("truncated", true);
        Map<String, Object> metadata = JSON.convertValue(out.path("truncation"), Map.class);
        metadata.put("returnedClaims", keep); metadata.put("nextClaimIndex", keep);
        metadata.put("droppedResults", rows(input).size() - keep); metadata.put("returnedSize", 0);
        candidate.put("truncation", metadata);
        for (int i = 0; i < 8; i++) {
            int size = bytes(ResponseJson.toJson(candidate));
            if (metadata.get("returnedSize").equals(size)) return size;
            metadata.put("returnedSize", size);
        }
        return bytes(ResponseJson.toJson(candidate));
    }
}
