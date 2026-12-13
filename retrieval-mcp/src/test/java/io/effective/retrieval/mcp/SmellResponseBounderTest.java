package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.DetectSmellsTool;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Local transport edge cases; all dispatch through the existing public seam before the fix exists. */
class SmellResponseBounderTest {
    static final int BOUND = 8_192;
    static final com.fasterxml.jackson.databind.ObjectMapper JSON = McpEntrypointFixture.JSON;

    @Test
    void keepsWholePrefixWithoutMutatingOrReinvokingProducer() throws Exception {
        Map<String, Object> input = page(40, 0, 17, 600);
        input.put("diagnostics", List.of(Map.of("code", "producer.warning", "message", "original warning")));
        JsonNode before = JSON.valueToTree(input);
        AtomicInteger calls = new AtomicInteger();
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("detect_smells", BOUND, args -> { calls.incrementAndGet(); return input; });
        String text = seam.callText("detect_smells", Map.of());
        JsonNode out = JSON.readTree(text);
        int kept = out.path("findingsCount").asInt();
        assertThat(kept).isBetween(1, 39);
        assertPrefix(out, input, kept);
        assertThat(out.path("omittedCount").asInt()).isEqualTo(57 - kept);
        assertThat(out.path("nextCursor").asText()).isEqualTo("offset:" + kept);
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(40 - kept);
        assertThat(out.path("diagnostics").get(0).path("code").asText()).isEqualTo("producer.warning");
        assertThat(out.path("diagnostics").toString()).contains("retrieval.response_truncated");
        assertWireSize(text, BOUND);
        assertThat(calls.get()).isEqualTo(1);
        assertThat((JsonNode) JSON.valueToTree(input)).isEqualTo(before);
    }

    @Test
    void confidenceDescribesOnlyDeliveredFindings() throws Exception {
        Map<String, Object> input = page(5, 0, 0, 80);
        rows(input).get(4).put("explanation", "z".repeat(20_000));
        JsonNode out = served(input, Map.of(), BOUND);
        assertThat(out.path("findingsCount").asInt()).isEqualTo(4);
        assertThat(out.path("responseConfidence")).isEqualTo(JSON.readTree("""
                {"highest":"EXACT","lowest":"MANUAL",
                 "countsByBand":{"EXACT":1,"INFERRED":1,"HEURISTIC":1,"MANUAL":1}}
                """));
        assertPrefix(out, input, 4);
        assertThat(out.path("nextCursor").asText()).isEqualTo("offset:4");
        assertThat(out.path("omittedCount").asInt()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {7, 8, 9})
    void completeRowsSurviveOnEitherSideOfHoistingThreshold(int keep) throws Exception {
        Map<String, Object> input = page(keep + 1, 0, 0, 80);
        rows(input).get(keep).put("explanation", "z".repeat(20_000));
        String text = servedText(input, Map.of(), BOUND);
        JsonNode out = JSON.readTree(text);
        assertThat(out.path("findingsCount").asInt()).isEqualTo(keep);
        assertThat(out.has("findingsDefaults")).isEqualTo(keep >= 8);
        assertPrefix(out, input, keep);
        assertWireSize(text, BOUND);
        assertThat(out.path("nextCursor").asText()).isEqualTo("offset:" + keep);
    }

    @Test
    void exactUtf8FitPassesUnchangedAndOneByteLessCutsWholeRows() throws Exception {
        Map<String, Object> input = page(20, 0, 0, 150);
        String expected = ResponseJson.toJson(input);
        int exact = bytes(expected);
        assertThat(exact).isGreaterThan(expected.length());
        assertThat(servedText(input, Map.of(), exact)).isEqualTo(expected);
        String cut = servedText(input, Map.of(), exact - 1);
        JsonNode out = JSON.readTree(cut);
        assertWireSize(cut, exact - 1);
        assertThat(out.path("findingsCount").asInt()).isBetween(1, 19);
        assertPrefix(out, input, out.path("findingsCount").asInt());
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-count", "fraction", "negative", "overflow", "text", "cursor", "missing-cursor", "terminal-cursor"})
    void refusesContradictoryPositionsWithoutInventingCountsOrCursor(String defect) throws Exception {
        Map<String, Object> input = page(40, 7, 5, 600);
        switch (defect) {
            case "wrong-count" -> input.put("findingsCount", 1);
            case "fraction" -> input.put("omittedCount", 1.5);
            case "negative" -> input.put("omittedCount", -1);
            case "overflow" -> input.put("omittedCount", Long.MAX_VALUE);
            case "text" -> input.put("findingsCount", "40");
            case "cursor" -> input.put("nextCursor", "offset:48");
            case "missing-cursor" -> input.remove("nextCursor");
            case "terminal-cursor" -> input.remove("omittedCount");
            default -> throw new AssertionError(defect);
        }
        JsonNode out = served(input, Map.of("cursor", "offset:7"), BOUND);
        assertRefusal(out, "inconsistent_page");
        assertThat(out.path("truncation").has("droppedResults")).isFalse();
        assertThat(out.has("omittedCount")).isFalse();
    }

    @Test
    void fittingContradictionIsByteIdentical() throws Exception {
        Map<String, Object> input = page(1, 0, 0, 10);
        input.put("findingsCount", 900);
        assertThat(servedText(input, Map.of(), BOUND)).isEqualTo(ResponseJson.toJson(input));
        assertThat(new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("detect_smells", BOUND), input)).isSameAs(input);
    }

    @Test
    void absentRequestContextCannotGuessTerminalOffset() throws Exception {
        Map<String, Object> input = page(40, 7, 0, 600);
        Object out = new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("detect_smells", BOUND), input);
        assertRefusal(JSON.readTree(ResponseJson.toJson(out)), "inconsistent_page");
    }

    @Test
    void indivisibleFindingIsARefusalNotAnEmptyScan() throws Exception {
        Map<String, Object> input = page(1, 0, 0, 20_000);
        String text = servedText(input, Map.of(), BOUND);
        JsonNode out = JSON.readTree(text);
        assertRefusal(out, "first_finding_too_large");
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(1);
        assertThat(out.path("freshness").asText()).isEqualTo("CURRENT");
        assertThat(out.path("diagnostics").toString()).contains("CLI smells").doesNotContain("defer");
        assertWireSize(text, BOUND);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3})
    void hugeEnvelopeRefusesEvenAnEmptyProducerPage(int count) throws Exception {
        Map<String, Object> input = page(count, 0, 0, 20);
        input.put("scopeEcho", Map.of("scope", "x".repeat(30_000)));
        input.put("generationId", "g".repeat(30_000));
        String text = servedText(input, Map.of(), BOUND);
        JsonNode out = JSON.readTree(text);
        assertRefusal(out, "envelope_too_large");
        assertThat(out.path("freshness").asText()).isEqualTo("CURRENT");
        assertThat(out.has("scopeEcho")).isFalse();
        assertThat(out.has("generationId")).isFalse();
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(count);
        assertWireSize(text, BOUND);
    }

    @Test
    void sameNamedCollectionInOtherToolKeepsExistingDeliveryBehavior() throws Exception {
        Map<String, Object> input = page(40, 0, 0, 600);
        Object legacy = new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("validate_refactoring", BOUND), input);
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("validate_refactoring", BOUND, args -> input);
        assertThat(seam.callText("validate_refactoring", Map.of())).isEqualTo(ResponseJson.toJson(legacy));
    }

    static Map<String, Object> page(int count, int offset, int omitted, int padding) {
        List<SmellFinding> findings = new ArrayList<>();
        Confidence[] bands = {Confidence.EXACT, Confidence.INFERRED, Confidence.HEURISTIC, Confidence.MANUAL};
        for (int i = 0; i < count; i++) {
            int position = offset + i;
            findings.add(SmellFinding.of("artifact.orphan", List.of("java.class:C" + position),
                    List.of(SmellEvidence.source("src/C" + position + ".java", 2, 8)),
                    Map.of("inboundCount", 0, "rank", position), bands[i % 4], "info",
                    "finding " + position + " " + "界".repeat(padding), List.of("get_artifact@C" + position)));
        }
        return DetectSmellsTool.toPayload(new DetectSmellsResult("ok", "gen-1", "gen-1", "CURRENT",
                Map.of("scope", "whole-project", "maxFindings", count), findings, count, omitted,
                omitted > 0 ? "offset:" + (offset + count) : null, List.of(),
                ResponseConfidenceCalculator.fromConfidences(findings.stream().map(SmellFinding::confidence).toList())));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("findings");
    }

    static String servedText(Map<String, Object> page, Map<String, Object> args, int bound) throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("detect_smells", bound, in -> page);
        return seam.callText("detect_smells", args);
    }

    static JsonNode served(Map<String, Object> page, Map<String, Object> args, int bound) throws Exception {
        return JSON.readTree(servedText(page, args, bound));
    }

    static List<JsonNode> expanded(JsonNode page) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode row : page.path("findings")) {
            ObjectNode expanded = JSON.createObjectNode();
            if (page.path("findingsDefaults").isObject()) expanded.setAll((ObjectNode) page.get("findingsDefaults"));
            expanded.setAll((ObjectNode) row);
            out.add(expanded);
        }
        return out;
    }

    static void assertPrefix(JsonNode out, Map<String, Object> input, int keep) {
        List<JsonNode> expected = expanded(JSON.valueToTree(ResponseJson.compact(input)));
        assertThat(expanded(out)).containsExactlyElementsOf(expected.subList(0, keep));
    }

    static void assertRefusal(JsonNode out, String reason) {
        assertThat(out.path("status").asText()).isEqualTo("detect_smells.delivery_refused");
        assertThat(out.path("truncated").asBoolean()).isTrue();
        assertThat(out.path("findingsCount").asInt(-1)).isZero();
        assertThat(out.path("truncation").path("reason").asText()).isEqualTo(reason);
        assertThat(out.has("findings")).isFalse();
        assertThat(out.has("nextCursor")).isFalse();
        assertThat(out.has("responseConfidence")).isFalse();
        assertThat(out.has("resultHandle")).isFalse();
        assertThat(out.path("diagnostics").get(0).path("code").asText()).isEqualTo("detect_smells.delivery_refused");
    }

    static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }

    static void assertWireSize(String text, int bound) throws Exception {
        JsonNode out = JSON.readTree(text);
        assertThat(bytes(text)).isLessThanOrEqualTo(bound);
        assertThat(out.path("truncation").path("returnedSize").asInt()).isEqualTo(bytes(text));
        assertThat(out.path("truncation").path("maxResponseSize").asInt()).isEqualTo(bound);
    }
}
