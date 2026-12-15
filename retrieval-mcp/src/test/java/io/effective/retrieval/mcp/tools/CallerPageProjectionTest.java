package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CallerPageProjectionTest {
    private static final GenerationFreshnessState CURRENT = GenerationFreshnessState.CURRENT;
    private static final String TOKEN = "p1.50." + "a".repeat(64);

    private static Map<String, Object> options() {
        return new HashMap<>(Map.of("name", "save", "callerTargets", true, "callerPage", "first"));
    }

    private static void invalid(Map<String, Object> options) {
        var parsed = ResolveSymbolTool.parse(options);
        assertThat(parsed.request()).isNull();
        assertThat(parsed.reject()).containsEntry("error", "invalid_parameters")
                .containsEntry("tool", "resolve_symbol").doesNotContainKeys("candidates", "noExactMatch");
    }

    @Test
    void declaredShapeAndReplayInstructions() throws Exception {
        try (var stream = getClass().getResourceAsStream("/mcp/tools/resolve_symbol.schema.json")) {
            var schema = new ObjectMapper().readTree(stream);
            var selector = schema.at("/inputSchema/properties/callerPage");
            assertThat(selector.path("type").asText()).isEqualTo("string");
            assertThat(selector.path("maxLength").asInt()).isEqualTo(128);
            assertThat(selector.path("description").asText()).contains("first", "nextCallerPage", "callerTargets");
            var output = schema.at("/outputSchema/oneOf/1/properties/nextCallerPage");
            assertThat(output.path("type").asText()).isEqualTo("string");
            assertThat(output.path("description").asText()).contains("generation", "remaining");
        }
    }

    @Test
    void acceptsOnlyExplicitMethodMode() {
        var values = options();
        var initial = ResolveSymbolTool.parse(values);
        assertThat(initial.reject()).isNull();
        assertThat(initial.request().callerPage()).isEqualTo("first");
        assertThat(initial.request().kind()).isEqualTo("java.method");
        values.put("kind", "java.method");
        values.put("callerPage", TOKEN);
        values.put("limit", 50L);
        var next = ResolveSymbolTool.parse(values);
        assertThat(next.request().callerPage()).isEqualTo(TOKEN);
        assertThat(next.request().limit()).isEqualTo(50);
        values.put("kind", "java.class");
        invalid(values);
        values.remove("kind");
        values.put("callerTargets", false);
        invalid(values);
        values.remove("callerTargets");
        invalid(values);
    }

    @Test
    void rejectsMalformedPageWithoutLegacyCoercions() {
        for (Object selector : List.of(true, false, "", " first", "first ", "FIRST", 0, List.of("first"),
                TOKEN + "x", "p1.0." + "b".repeat(64), "x".repeat(129))) {
            var values = options();
            values.put("callerPage", selector);
            invalid(values);
        }
        for (Object size : List.of(-1, 0, 51, 1.1, true, "1", "", 4294967297L, BigInteger.TEN.pow(50))) {
            var values = options();
            values.put("limit", size);
            invalid(values);
        }
        for (String key : List.of("name", "callerPage", "limit", "kind")) {
            var values = options();
            values.put(key, null);
            invalid(values);
        }
        var values = options();
        values.put("name", List.of("save"));
        invalid(values);
        values.remove("callerPage");
        values.put("name", "save");
        values.put("limit", 51);
        assertThat(ResolveSymbolTool.parse(values).request().limit()).isEqualTo(51);
    }

    @Test
    void refusalCannotImplyAnEmptyResult() {
        var result = new ResolveSymbolOutcome(ResolveSymbolOutcome.Variant.NONE, null, List.of(), 0,
                false, "g", CURRENT, List.of(), List.of(), List.of(), null, true);
        var page = ResolveSymbolTool.toPayload(result, true);
        assertThat(page).containsEntry("error", "caller_targets_unavailable")
                .containsEntry("code", "caller.page_mismatch").containsEntry("generationId", "g");
        assertThat(page.get("message").toString()).containsIgnoringCase("restart");
        assertThat(page).doesNotContainKeys("none", "noExactMatch", "nearMisses", "candidates",
                "unique", "nextCallerPage");
    }

    private static ResolveSymbolOutcome candidate(String token) {
        String qn = "p.Store#save()";
        var row = new ResolvedRef("java.method:" + qn, "java.method", "save", qn, Confidence.EXACT,
                List.of(), "F.java:L1", 51);
        return new ResolveSymbolOutcome(ResolveSymbolOutcome.Variant.CANDIDATES, null, List.of(row),
                token == null ? 0 : 1, token != null, "g", CURRENT, List.of(), List.of(), List.of(), token, false);
    }

    @Test
    void unavailableFinalDeclarationIsRetainedAtItsAbsoluteRank() throws Exception {
        var result = ResolveSymbolTool.toPayload(candidate(null), true);
        assertThat(result).containsEntry("omittedCount", 0).containsEntry("truncated", false)
                .doesNotContainKeys("unique", "nextCallerPage");
        var row = new ObjectMapper().readTree(ResponseJson.toJson(result)).at("/candidates/0");
        assertThat(row.path("rank").asInt()).isEqualTo(51);
        assertThat(row.has("callerTargetUnavailable")).isTrue();
        assertThat(row.has("callerTarget")).isFalse();
        assertThat(row.path("artifactId").asText()).isEqualTo("java.method:p.Store#save()");
    }

    @Test
    void utf8BoundCountsTheContinuationAndRefusesAnOversizePageInFull() {
        var source = candidate(TOKEN);
        var page = ResolveSymbolTool.toPayload(source, true);
        assertThat(page).containsEntry("nextCallerPage", TOKEN).containsEntry("truncated", true);
        page.put("padding", "é");
        int base = ResponseJson.toJson(page).getBytes(StandardCharsets.UTF_8).length;
        String padding = "é" + "z".repeat(65536 - base);
        page.put("padding", padding);
        assertThat(ResponseJson.toJson(page).getBytes(StandardCharsets.UTF_8)).hasSize(65536);
        assertThat(CallerTargetProjection.bounded(source, page)).isSameAs(page);
        page.put("padding", padding + "x");
        assertThat(ResponseJson.toJson(page).getBytes(StandardCharsets.UTF_8)).hasSize(65537);
        var rejected = CallerTargetProjection.bounded(source, page);
        assertThat(rejected).containsEntry("code", "caller.response_too_large")
                .doesNotContainKeys("candidates", "nextCallerPage", "padding");
    }
}
