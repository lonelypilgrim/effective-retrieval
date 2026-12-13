package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.MaddConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** FR-039: with autoDefaultEnabled=false, an absent deliveryPolicy must NOT silently defer. */
class MaddAutoDefaultGateTest {

    private Map<String, Object> overThreshold() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "r");
        payload.put("blob", "x".repeat(40_000));
        return payload;
    }

    @Test
    void gateOffAbsentPolicyDeliversDirectEvenOverThreshold() throws Exception {
        MaddConfig gateOff = new MaddConfig(32_768, 64, 32L * 1024 * 1024, 300_000, 900_000, false);
        MaddSeamTestSupport s = new MaddSeamTestSupport(gateOff);
        Map<String, Object> payload = overThreshold();
        s.register("search_artifacts", 262_144, in -> payload);
        // No deliveryPolicy arg → gate OFF → DIRECT (byte-identical, no envelope).
        String text = s.callText("search_artifacts", Map.of());
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void gateOnAbsentPolicyDefersOverThreshold() throws Exception {
        MaddConfig gateOn = new MaddConfig(32_768, 64, 32L * 1024 * 1024, 300_000, 900_000, true);
        MaddSeamTestSupport s = new MaddSeamTestSupport(gateOn);
        s.register("search_artifacts", 262_144, in -> overThreshold());
        JsonNode env = s.call("search_artifacts", Map.of());
        assertThat(env.path("status").asText()).isEqualTo("deferred");
    }

    @Test
    void explicitDeferDefersEvenWhenGateOff() throws Exception {
        MaddConfig gateOff = new MaddConfig(32_768, 64, 32L * 1024 * 1024, 300_000, 900_000, false);
        MaddSeamTestSupport s = new MaddSeamTestSupport(gateOff);
        s.register("search_artifacts", 262_144, in -> overThreshold());
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
    }
}
