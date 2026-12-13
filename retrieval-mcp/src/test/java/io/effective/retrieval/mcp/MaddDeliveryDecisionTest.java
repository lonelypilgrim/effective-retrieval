package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.MaddConfig;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The auto/defer/direct delivery decision at the byte seam (FR-002–FR-006, FR-010). */
class MaddDeliveryDecisionTest {

    private Map<String, Object> payloadOfBytes(int approxBytes) {
        // search-shaped payload whose serialized size we can grow.
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "results");
        payload.put("pageInfo", Map.of("total", 1, "returned", 1, "hasMore", false));
        payload.put("blob", "x".repeat(approxBytes));
        return payload;
    }

    private int serializedBytes(Object payload) {
        return ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    void belowThresholdDeliversDirectAndByteIdenticalToPreMadd() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = payloadOfBytes(10); // well under threshold.
        s.register("search_artifacts", 65_536, in -> payload);

        String text = s.callText("search_artifacts", Map.of("deliveryPolicy", "auto"));
        // FIX 2: the served direct bytes equal ResponseJson.toJson(canonical) exactly (measure==emit).
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
        // No deferral envelope keys.
        JsonNode parsed = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        assertThat(parsed.has("resultHandle")).isFalse();
        assertThat(parsed.has("status")).isFalse();
    }

    @Test
    void aboveThresholdDefersWithNoDataAndExactMetaSizeBytes() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        // threshold for 65536 = 32768; make payload exceed it.
        Map<String, Object> payload = payloadOfBytes(40_000);
        int exactBytes = serializedBytes(payload);
        s.register("search_artifacts", 65_536, in -> payload);

        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("resultHandle").asText()).startsWith("rh_");
        assertThat(env.path("snapshotId").asText()).isEqualTo("index:artifacts-1:graph-1");
        // FR-010: meta.size.bytes == exact ResponseJson byte count.
        assertThat(env.path("meta").path("size").path("bytes").asInt()).isEqualTo(exactBytes);
        // FR-020: no result data payload.
        assertThat(env.has("blob")).isFalse();
        assertThat(env.path("meta").path("size").path("wouldExceedDirectThreshold").asBoolean()).isTrue();
    }

    @Test
    void atThresholdIsInclusiveDirect() throws Exception {
        // Build a tool whose payload serializes to EXACTLY the threshold, then assert direct.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        MaddConfig config = s.context.config();
        int threshold = config.directThresholdBytes(65_536); // 32768
        // grow the blob until exactly threshold.
        int blob = threshold;
        Map<String, Object> payload;
        while (true) {
            payload = payloadOfBytes(blob);
            int b = serializedBytes(payload);
            if (b == threshold) {
                break;
            }
            blob += (threshold - b);
            if (blob < 0) {
                throw new IllegalStateException("could not hit threshold exactly");
            }
        }
        final Map<String, Object> fixed = payload;
        s.register("search_artifacts", 65_536, in -> fixed);
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        // at-threshold → fits → direct (no status/handle).
        assertThat(env.has("status")).isFalse();
        assertThat(env.has("resultHandle")).isFalse();
    }

    @Test
    void deferPolicyAlwaysDefersRegardlessOfSize() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = payloadOfBytes(5); // tiny.
        s.register("impact", 65_536, in -> payload);
        JsonNode env = s.call("impact", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("resultHandle").asText()).startsWith("rh_");
    }

    @Test
    void directPolicyDeliversImmediatelyWithHardTruncationWhenOverHardBound() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        // search_artifacts result is a List so the truncator can bound it.
        List<String> big = List.of("a".repeat(2_000), "b".repeat(2_000), "c".repeat(2_000));
        s.register("search_artifacts", 1_200, in -> big);
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "direct"));
        // Existing bounded-response framing (truncation metadata), not a MADD envelope.
        assertThat(env.path("truncated").asBoolean()).isTrue();
        assertThat(env.path("truncation").path("maxResponseSize").asInt()).isEqualTo(1_200);
    }
}
