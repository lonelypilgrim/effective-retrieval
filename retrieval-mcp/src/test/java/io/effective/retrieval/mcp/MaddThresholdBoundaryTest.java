package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** FR-006 boundary cases: threshold-minus-1 → direct, exact → direct, threshold-plus-1 → deferred. */
class MaddThresholdBoundaryTest {

    /** Builds a payload that serializes to EXACTLY {@code targetBytes} via a padded string field. */
    private Map<String, Object> payloadOfExactBytes(int targetBytes) {
        // Iteratively size: the fixed scaffold + a "blob" string padded to hit the exact byte count.
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("k", "v");
        payload.put("blob", "");
        int scaffold = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        int pad = targetBytes - scaffold;
        if (pad < 0) {
            throw new IllegalArgumentException("target too small");
        }
        payload.put("blob", "x".repeat(pad));
        int actual = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        // Adjust if compaction shifted anything (it won't for a plain string, but be exact).
        if (actual != targetBytes) {
            payload.put("blob", "x".repeat(Math.max(0, pad + (targetBytes - actual))));
        }
        return payload;
    }

    private boolean defers(int targetBytes) throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = payloadOfExactBytes(targetBytes);
        // sanity: the payload truly serializes to targetBytes.
        assertThat(ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length).isEqualTo(targetBytes);
        s.register("search_artifacts", 65_536, in -> payload);
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        return "deferred".equals(env.path("status").asText());
    }

    @Test
    void exactlyAtThresholdIsDirect() throws Exception {
        int threshold = 32_768; // min(65536/2, 32768)
        assertThat(defers(threshold)).isFalse();
    }

    @Test
    void thresholdMinusOneIsDirect() throws Exception {
        assertThat(defers(32_767)).isFalse();
    }

    @Test
    void thresholdPlusOneIsDeferred() throws Exception {
        assertThat(defers(32_769)).isTrue();
    }
}
