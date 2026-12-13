package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** US1 (FR-037): an oversized search deferral reports exact counts/bands/diagnostics/hints, no data. */
class MaddSearchDeferralTest {

    private Map<String, Object> bigSearchPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "many results");
        List<Map<String, Object>> results = new java.util.ArrayList<>();
        for (int i = 0; i < 800; i++) {
            results.add(Map.of("id", "java.class:com.example.pkg.Type" + i,
                    "explanation", "matched on name token and signature for candidate number " + i));
        }
        payload.put("results", results);
        payload.put("pageInfo", Map.of("total", 9000, "returned", 800, "hasMore", true,
                "omittedCount", 8200, "cursor", "page2"));
        payload.put("responseConfidence", Map.of("countsByBand", Map.of("EXACT", 50, "STRONG", 350)));
        payload.put("diagnostics", List.of(Map.of("code", "retrieval.too_many_results",
                "severity", "WARN", "message", "narrow the query")));
        payload.put("refinementHints", List.of(Map.of("suggestedPatch", Map.of("maxResults", 20),
                "description", "fewer results")));
        return payload;
    }

    @Test
    void oversizedSearchDefersWithExactStatsAndHintsAndNoData() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = bigSearchPayload();
        int exactBytes = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        s.register("search_artifacts", 262_144, in -> payload);

        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("meta").path("size").path("bytes").asInt()).isEqualTo(exactBytes);

        JsonNode result = env.path("meta").path("result");
        assertThat(result.path("total").asInt()).isEqualTo(9000);
        assertThat(result.path("returned").asInt()).isEqualTo(800);
        assertThat(result.path("hasMore").asBoolean()).isTrue();
        assertThat(result.path("omittedCount").asInt()).isEqualTo(8200);

        JsonNode bands = env.path("meta").path("quality").path("confidenceBands");
        assertThat(bands.path("EXACT").asInt()).isEqualTo(50);
        assertThat(bands.path("STRONG").asInt()).isEqualTo(350);

        assertThat(env.path("meta").path("diagnostics").get(0).path("code").asText())
                .isEqualTo("retrieval.too_many_results");
        assertThat(env.path("meta").path("hints")).isNotEmpty();
        assertThat(env.path("meta").path("hints").get(0).has("suggestedPatch")).isTrue();

        // Envelope is small and carries NO result data.
        assertThat(env.has("results")).isFalse();
        int envelopeBytes = ResponseJson.toJson(McpEntrypointFixture.JSON.convertValue(env, Map.class))
                .getBytes(StandardCharsets.UTF_8).length;
        assertThat(envelopeBytes).isLessThan(8 * 1024);
    }
}
