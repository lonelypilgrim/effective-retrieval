package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ImpactRowCarrierTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String CODE = "retrieval.response_truncated";
    static final String ORIGIN = "java.method:p.Target#run()";
    private final McpResponseTruncator truncator = new McpResponseTruncator();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void terminalAndIntermediatePagesResumeAtTheFirstWithheldRow(boolean terminal) throws Exception {
        Map<String, Object> input = page(terminal ? 95 : 150, 15, 80, 500);
        String before = ResponseJson.toJson(input);
        JsonNode served = wire(bound(input, 8_192));
        int kept = served.path("impacted").size();

        assertThat(kept).isBetween(1, 79);
        assertThat(ids(served)).isEqualTo(ids(wire(input)).subList(0, kept));
        assertPosition(served, terminal ? 95 : 150, 15, kept);
        assertThat(served.path("truncation").path("droppedResults").asInt()).isEqualTo(80 - kept);
        assertThat(served.path("pageInfo").has("byteEstimate")).isFalse();
        assertThat(served.path("pageInfo").has("tokenEstimate")).isFalse();
        assertThat(served.path("completeness").path("state").asText()).isEqualTo("truncated");
        assertDeliveryBound(served, 8_192);
        assertThat(served.path("completeness").has("posture")).isEqualTo(!terminal);
        if (!terminal) assertThat(served.path("completeness").path("posture").asText()).isEqualTo("open");
        String command = served.path("continuation").path("followupQuery").asText("");
        assertThat(command).isEqualTo(terminal ? "" : command(80, cursor(15 + kept)));
        JsonNode hint = served.path("followUpHints").get(0);
        assertThat(hint.path("targetTool").asText()).isEqualTo("impact");
        assertThat(hint.path("suggestedParameters")).isEqualTo(JSON.valueToTree(Map.of("cursor", cursor(15 + kept))));
        assertThat(hint.path("reason").asText()).contains("original arguments");
        assertThat(served.path("continuation").path("narrowingHints").toString()).doesNotContain("max_results");
        List<String> keys = new ArrayList<>();
        served.fieldNames().forEachRemaining(keys::add);
        assertThat(keys.indexOf("completeness")).isLessThan(keys.indexOf("impacted"));
        assertThat(keys.indexOf("continuation")).isEqualTo(keys.indexOf("freshnessState") + 1);
        assertThat(served.path("uncertainty")).isEqualTo(wire(input).path("uncertainty"));
        assertThat(served.path("impactedKindHistogram")).isEqualTo(wire(input).path("impactedKindHistogram"));
        assertThat(ResponseJson.toJson(input)).isEqualTo(before);
        assertBytes(served, 8_192);
    }

    @Test
    void retainedConfidenceComesFromRowsIncludingDissentersAndCachedDefaults() throws Exception {
        Map<String, Object> input = page(80, 0, 80, 500);
        Map<String, Object> compacted = parsed(wire(input));
        assertThat(compacted).containsKey("impactedDefaults");
        JsonNode raw = wire(bound(input, 8_192));
        JsonNode cached = wire(bound(compacted, 8_192));
        for (JsonNode served : List.of(raw, cached)) {
            int kept = served.path("impacted").size();
            assertThat(expand(served)).isEqualTo(expand(wire(input)).subList(0, kept));
            int heuristic = (kept + 9) / 10; // rows 0, 10, 20, ... are dissenters
            assertThat(served.path("responseConfidence").path("countsByBand"))
                    .isEqualTo(JSON.valueToTree(Map.of("EXACT", kept - heuristic, "HEURISTIC", heuristic)));
            assertThat(served.path("responseConfidence").path("highest").asText()).isEqualTo("EXACT");
            assertThat(served.path("responseConfidence").path("lowest").asText()).isEqualTo("HEURISTIC");
        }
    }

    @Test
    void cachedDefaultsSurviveBelowEightRowsButDisappearWithZeroRows() throws Exception {
        Map<String, Object> compacted = parsed(wire(page(20, 0, 20, 1_000)));
        assertThat(compacted).containsKey("impactedDefaults");
        JsonNode served = wire(bound(compacted, 4_096));
        assertThat(served.path("impacted").size()).isBetween(1, 7);
        assertThat(served.path("impactedDefaults")).isEqualTo(wire(compacted).path("impactedDefaults"));
        assertThat(expand(served)).isEqualTo(expand(wire(compacted)).subList(0, served.path("impacted").size()));

        JsonNode zero = wire(bound(parsed(wire(page(20, 0, 20, 10_000))), 2_048));
        assertThat(zero.has("impacted")).isFalse();
        assertThat(zero.has("impactedDefaults")).isFalse();
        assertThat(zero.has("responseConfidence")).isFalse();
        assertThat(zero.path("truncation").path("reason").asText()).isEqualTo("first_item_too_large");
        assertThat(zero.path("completeness").path("state").asText()).isEqualTo("budget-partial");
        assertThat(zero.path("pageInfo").path("omittedCount").asInt()).isEqualTo(20);
        assertThat(zero.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(zero.path("pageInfo").has("cursor")).isFalse();
        assertThat(zero.has("continuation")).isFalse();
        assertThat(zero.path("followUpHints").toString()).doesNotContain("detailLevel");
        assertDeliveryBound(zero, 2_048);
        assertBytes(zero, 2_048);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void successiveTrimsPreserveStartCanonicalSizeAndCumulativeDrops(boolean parseBetween) throws Exception {
        Map<String, Object> input = page(200, 30, 120, 500);
        int originalBytes = ResponseJson.toJson(input).getBytes(StandardCharsets.UTF_8).length;
        Map<String, Object> first = bound(input, 20_000);
        assertThat(first.get("truncation")).isInstanceOf(McpTruncationMetadata.class);
        Map<String, Object> second = bound(parseBetween ? parsed(wire(first)) : first, 8_192);
        JsonNode served = wire(second);
        int kept = served.path("impacted").size();
        assertThat(kept).isBetween(1, wire(first).path("impacted").size() - 1);
        assertPosition(served, 200, 30, kept);
        assertThat(served.path("truncation").path("measuredOriginalSize").asInt()).isEqualTo(originalBytes);
        assertThat(served.path("truncation").path("droppedResults").asInt()).isEqualTo(120 - kept);
        assertThat(codes(served)).containsExactly("fixture.info", CODE);
        assertThat(served.path("diagnostics").get(1).path("severity").asText()).isEqualTo("WARN");
        assertDeliveryBound(served, 8_192);
        assertBytes(served, 8_192);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "fraction", "overflow", "negative", "returned", "omitted", "hasMore", "offset", "cursor", "encoding", "noPageInfo"})
    void invalidPositionsNeverMintCursors(String defect) throws Exception {
        Map<String, Object> input = page(150, 10, 80, 500);
        Map<String, Object> info = map(input.get("pageInfo"));
        switch (defect) {
            case "missing" -> info.remove("total");
            case "fraction" -> info.put("total", 150.5);
            case "overflow" -> info.put("total", Long.MAX_VALUE);
            case "negative" -> info.put("omittedCount", -1);
            case "returned" -> info.put("returned", 79);
            case "omitted" -> info.put("omittedCount", 149);
            case "hasMore" -> info.put("hasMore", false);
            case "offset" -> map(input.get("continuation")).put("offset", 100);
            case "cursor" -> info.put("cursor", cursor(100));
            case "encoding" -> info.put("cursor", "!not-base64!");
            case "noPageInfo" -> input.remove("pageInfo");
            default -> throw new AssertionError(defect);
        }
        JsonNode served = wire(bound(input, 8_192));
        assertThat(served.path("impacted").size()).isBetween(1, 79);
        assertThat(served.path("pageInfo").has("cursor")).isFalse();
        assertThat(served.path("pageInfo").has("omittedCount")).isFalse();
        assertThat(served.path("pageInfo").has("total")).isFalse();
        assertThat(served.has("continuation")).isFalse();
        assertThat(served.path("followUpHints").get(0).path("reason").asText()).contains("cannot be resumed");
        assertThat(served.path("followUpHints").get(0).path("suggestedParameters").has("cursor")).isFalse();
        assertBytes(served, 8_192);
    }

    @Test
    void noCommandIsGuessedWhenItsTerminalCursorDoesNotMatch() throws Exception {
        Map<String, Object> input = page(150, 10, 80, 500);
        map(input.get("continuation")).put("followupQuery", "impact 'contains " + cursor(90) + " inside' --cursor other");
        JsonNode served = wire(bound(input, 8_192));
        assertPosition(served, 150, 10, served.path("impacted").size());
        assertThat(served.path("continuation").has("followupQuery")).isFalse();
    }

    @Test
    void exactIntegralNumbersAreNormalizedOnTheWire() throws Exception {
        Map<String, Object> input = page(150, 10, 80, 500);
        map(input.get("pageInfo")).put("total", new java.math.BigDecimal("150.0"));
        map(input.get("pageInfo")).put("returned", 80.0);
        map(input.get("pageInfo")).put("omittedCount", 60L);
        JsonNode served = wire(bound(input, 8_192));
        assertThat(served.path("pageInfo").path("total").isIntegralNumber()).isTrue();
        assertPosition(served, 150, 10, served.path("impacted").size());
        assertBytes(served, 8_192);
    }

    @Test
    void unknownConfidenceIsNeverInventedAndUnderBoundPagesAreUnchanged() throws Exception {
        Map<String, Object> small = page(2, 0, 2, 10);
        assertThat(truncator.enforce(MaddSeamTestSupport.descriptor("impact", 65_536), small)).isSameAs(small);
        Map<String, Object> input = page(80, 0, 80, 500);
        rows(input).forEach(row -> row.put("confidence", "UNKNOWN"));
        JsonNode served = wire(bound(input, 8_192));
        assertThat(served.has("responseConfidence")).isFalse();
    }

    @Test
    void envelopeRefusalKeepsFreshnessAndNeverReinterpretsAReadModelSkip() throws Exception {
        Map<String, Object> input = page(80, 0, 80, 50);
        input.put("originArtifactId", "java.method:" + "x".repeat(10_000));
        JsonNode minimal = wire(bound(input, 2_048));
        assertThat(minimal.path("freshnessState").asText()).isEqualTo("CURRENT");
        assertThat(minimal.path("completeness").path("state").asText()).isEqualTo("budget-partial");
        assertThat(minimal.path("truncation").path("reason").asText()).isEqualTo("envelope_too_large");
        assertThat(minimal.path("truncation").path("droppedResults").asInt()).isEqualTo(80);
        assertThat(codes(minimal)).containsExactly(CODE);
        assertThat(minimal.has("originArtifactId")).isFalse();
        assertThat(minimal.has("pageInfo")).isFalse();
        assertThat(minimal.has("continuation")).isFalse();
        assertBytes(minimal, 2_048);

        Map<String, Object> skipped = page(80, 1, 0, 0);
        skipped.put("originArtifactId", input.get("originArtifactId"));
        JsonNode skipRefusal = wire(bound(skipped, 2_048));
        assertThat(skipRefusal.has("continuation")).isFalse();
        assertThat(skipRefusal.has("pageInfo")).isFalse();
        assertThat(skipRefusal.path("truncation").path("droppedResults").asInt()).isZero();
    }

    @Test
    void recognitionRequiresOriginAndPreservesExistingDataPrecedence() {
        Map<String, Object> input = page(20, 0, 20, 10);
        assertThat(RowCarrier.of(input)).isPresent();
        input.remove("originArtifactId");
        assertThat(RowCarrier.of(input)).isEmpty();
        input.put("originArtifactId", ORIGIN);
        input.put("data", List.of("earlier shape"));
        assertThat(RowCarrier.of(input).orElseThrow()).isInstanceOf(RowCarrier.DataRows.class);
    }

    @Test
    void unrelatedBoundsAndClosedPostureSurviveButObsoleteAdviceAndDuplicateDiagnosticsDoNot() throws Exception {
        Map<String, Object> input = page(150, 10, 80, 500);
        Map<String, Object> visitBound = Map.of("name", "traceNodeBudget", "limit", 10_000, "relaxable", false);
        input.put("completeness", Map.of("state", "truncated", "posture", "closed", "bounds", List.of(
                Map.of("name", "maxResults", "relaxable", true), visitBound,
                Map.of("name", "maxResponseSize", "relaxable", true),
                Map.of("name", "mcpDeliveryBytes", "limit", 20_000, "relaxable", false))));
        input.put("diagnostics", List.of(CODE, Map.of("code", "first", "severity", "INFO"),
                Map.of("code", CODE, "severity", "WARN"), Map.of("code", "last", "severity", "WARN")));
        JsonNode served = wire(bound(input, 8_192));
        assertThat(served.path("completeness").path("posture").asText()).isEqualTo("closed");
        assertThat(served.path("completeness").path("bounds")).isEqualTo(JSON.valueToTree(List.of(
                visitBound, Map.of("name", "mcpDeliveryBytes", "limit", 8_192, "relaxable", false))));
        assertThat(codes(served)).containsExactly("first", "last", CODE);
        assertThat(served.path("diagnostics").get(2).path("message").asText()).contains("partial response");
        assertBytes(served, 8_192);
    }

    @Test
    void removingOversizedAdviceCanKeepAllRowsWithoutInventingFurtherWork() throws Exception {
        Map<String, Object> input = page(2, 0, 2, 10);
        input.put("followUpHints", List.of(Map.of("reason", "x".repeat(20_000))));
        JsonNode served = wire(bound(input, 4_096));
        assertThat(ids(served)).containsExactlyElementsOf(ids(wire(input)));
        assertThat(served.path("truncation").path("droppedResults").asInt()).isZero();
        assertThat(served.path("pageInfo").path("hasMore").asBoolean()).isFalse();
        assertThat(served.path("pageInfo").path("omittedCount").asInt()).isZero();
        assertThat(served.has("continuation")).isFalse();
        assertThat(served.path("followUpHints").get(0).path("reason").asText()).contains("no continuation is needed");
        assertBytes(served, 4_096);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> bound(Map<String, Object> page, int bytes) {
        Object result = truncator.enforce(MaddSeamTestSupport.descriptor("impact", bytes), page);
        assertThat(result).as("impact must remain a row page instead of top-level-key truncation").isInstanceOf(Map.class);
        return (Map<String, Object>) result;
    }

    static Map<String, Object> page(int total, int start, int count, int padding) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("originArtifactId", ORIGIN);
        int end = start + count;
        boolean more = end < total;
        if (more) out.put("completeness", new LinkedHashMap<>(Map.of("state", "truncated", "posture", "open",
                "bounds", List.of(Map.of("name", "maxResults", "relaxable", true)))));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = start; i < end; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "java.method:p.C%06d%s#run()".formatted(i, "x".repeat(padding)));
            row.put("name", "run");
            row.put("kind", "java.method");
            row.put("location", new LinkedHashMap<>(Map.of("path", "src/C" + i + ".java", "startLine", i + 1,
                    "endLine", i + 4, "rangePrecision", "EXACT", "coordinateSource", "AST")));
            row.put("confidence", i % 10 == 0 ? "HEURISTIC" : "EXACT");
            row.put("hopDistance", 1);
            row.put("linkType", "calls");
            rows.add(row);
        }
        out.put("impacted", rows);
        out.put("freshnessState", "CURRENT");
        if (more) out.put("continuation", new LinkedHashMap<>(Map.of("cursor", cursor(end), "offset", end,
                "hasMore", true, "followupQuery", command(count, cursor(end)), "narrowingHints", List.of("raise max_results"))));
        out.put("diagnostics", List.of(Map.of("code", "fixture.info", "severity", "INFO")));
        out.put("responseConfidence", Map.of("highest", "EXACT", "lowest", "HEURISTIC", "countsByBand", Map.of("EXACT", count)));
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("total", total); info.put("returned", count); info.put("hasMore", more);
        info.put("omittedCount", total - end); info.put("cursor", more ? cursor(end) : null);
        info.put("byteEstimate", 100_000); info.put("tokenEstimate", 25_000);
        out.put("pageInfo", info);
        out.put("uncertainty", Map.of("clean", false, "heuristicLinkCount", total / 10));
        out.put("impactedKindHistogram", List.of(Map.of("kind", "java.method", "count", total)));
        return out;
    }

    static String command(int count, String cursor) {
        return "impact '" + ORIGIN + "' --max-depth 1 --max-results " + count + " --include-may --cursor " + cursor;
    }
    static String cursor(int offset) { return Base64.getEncoder().encodeToString(Integer.toString(offset).getBytes(StandardCharsets.UTF_8)); }
    static JsonNode wire(Object value) throws Exception { return JSON.readTree(ResponseJson.toJson(value)); }
    static Map<String, Object> parsed(JsonNode value) { return JSON.convertValue(value, new TypeReference<>() {}); }
    @SuppressWarnings("unchecked") static Map<String, Object> map(Object value) { return (Map<String, Object>) value; }
    @SuppressWarnings("unchecked") static List<Map<String, Object>> rows(Map<String, Object> page) { return (List<Map<String, Object>>) page.get("impacted"); }
    static List<String> ids(JsonNode page) { List<String> ids = new ArrayList<>(); page.path("impacted").forEach(r -> ids.add(r.path("id").asText())); return ids; }
    static List<String> codes(JsonNode page) { List<String> codes = new ArrayList<>(); page.path("diagnostics").forEach(d -> codes.add(d.isTextual() ? d.asText() : d.path("code").asText())); return codes; }
    static List<Map<String, Object>> expand(JsonNode page) {
        List<Map<String, Object>> expanded = new ArrayList<>();
        Map<String, Object> defaults = page.has("impactedDefaults") ? parsed(page.get("impactedDefaults")) : Map.of();
        page.path("impacted").forEach(row -> {
            Map<String, Object> merged = new LinkedHashMap<>(defaults);
            merged.putAll(parsed(row));
            Map<String, Object> location = new LinkedHashMap<>(defaults.get("location") instanceof Map<?, ?> d ? map(d) : Map.of());
            if (row.has("location")) location.putAll(parsed(row.get("location")));
            if (!location.isEmpty()) merged.put("location", location);
            expanded.add(merged);
        });
        return expanded;
    }
    static void assertPosition(JsonNode page, int total, int start, int kept) {
        assertThat(page.path("pageInfo").path("total").asInt()).isEqualTo(total);
        assertThat(page.path("pageInfo").path("returned").asInt()).isEqualTo(kept);
        assertThat(page.path("pageInfo").path("omittedCount").asInt()).isEqualTo(total - start - kept);
        assertThat(page.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(page.path("pageInfo").path("cursor").asText()).isEqualTo(cursor(start + kept));
        assertThat(page.path("continuation").path("cursor").asText()).isEqualTo(cursor(start + kept));
        assertThat(page.path("continuation").path("offset").asInt()).isEqualTo(start + kept);
        assertThat(page.path("continuation").path("hasMore").asBoolean()).isTrue();
    }
    static void assertDeliveryBound(JsonNode page, int bound) {
        assertThat(page.path("completeness").path("bounds"))
                .isEqualTo(JSON.valueToTree(List.of(Map.of("name", "mcpDeliveryBytes", "limit", bound, "relaxable", false))));
    }
    static void assertBytes(JsonNode page, int bound) throws Exception {
        int bytes = JSON.writeValueAsBytes(page).length;
        assertThat(bytes).isLessThanOrEqualTo(bound);
        assertThat(page.path("truncation").path("returnedSize").asInt()).isEqualTo(bytes);
    }
}
