package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.MaddConfig;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 187 (179-FU) US1 — with the SHIPPED {@link MaddConfig#defaults()} (now {@code
 * autoDefaultEnabled = true}, FR-012) an over-threshold result deferred behind a {@code resultHandle}
 * under the DEFAULT (unstated) policy, while preserving every 179 invariant: under-threshold
 * byte-identity (FR-015), full-cache-read byte-identity + execute-once (FR-009/FR-016), envelope under
 * 8 KiB (FR-019). Explicit {@code direct} never defers; explicit {@code defer} always defers — the
 * flip changes only the {@code auto} default, not the machinery.
 *
 * <p>Uses {@code new MaddSeamTestSupport(MaddConfig.defaults())} to drive the SHIPPED default through
 * the real seam (the no-arg ctor already passes an explicit true config; this binds the assertion to
 * {@code defaults()} itself).
 */
class MaddAutoOnDefaultBehaviorTest {

    private MaddSeamTestSupport defaultSeam() {
        return new MaddSeamTestSupport(MaddConfig.defaults());
    }

    private Map<String, Object> payloadOfBytes(int targetBytes) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("k", "v");
        payload.put("blob", "");
        int scaffold = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        payload.put("blob", "x".repeat(Math.max(0, targetBytes - scaffold)));
        int actual = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        if (actual != targetBytes) {
            payload.put("blob", "x".repeat(Math.max(0, targetBytes - scaffold + (targetBytes - actual))));
        }
        return payload;
    }

    @Test
    void shippedDefaultIsAutoOn() {
        assertThat(MaddConfig.defaults().autoDefaultEnabled()).isTrue();
    }

    @Test
    void overThresholdDefaultPolicyDefersWithHandleNoDataUnder8KiB() throws Exception {
        MaddSeamTestSupport s = defaultSeam();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", List.of("a", "b"));
        payload.put("blob", "x".repeat(40_000));
        int exactBytes = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        s.register("search_artifacts", 262_144, in -> payload);

        // NO deliveryPolicy → resolves to auto (the shipped default).
        JsonNode env = s.call("search_artifacts", Map.of());
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("resultHandle").asText()).startsWith("rh_");
        assertThat(env.path("meta").path("size").path("bytes").asInt()).isEqualTo(exactBytes);
        // NO result data in the envelope (FR-020).
        assertThat(env.has("data")).isFalse();
        int envelopeBytes = ResponseJson.toJson(McpEntrypointFixture.JSON.convertValue(env, Map.class))
                .getBytes(StandardCharsets.UTF_8).length;
        assertThat(envelopeBytes).isLessThan(8 * 1024);
    }

    @Test
    void underThresholdDefaultPolicyDeliversDirectByteIdentical() throws Exception {
        MaddSeamTestSupport s = defaultSeam();
        Map<String, Object> payload = payloadOfBytes(5_000); // under the 32768 threshold.
        s.register("search_artifacts", 262_144, in -> payload);
        String text = s.callText("search_artifacts", Map.of());
        // Byte-identical to the direct payload (FR-015): no envelope, no deferral.
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void thresholdBoundaryUnderDefaultPolicy() throws Exception {
        // threshold = min(262144/2, 32768) = 32768; strict > defers.
        assertThat(defersUnderDefault(32_767)).isFalse();
        assertThat(defersUnderDefault(32_768)).isFalse();
        assertThat(defersUnderDefault(32_769)).isTrue();
    }

    private boolean defersUnderDefault(int targetBytes) throws Exception {
        MaddSeamTestSupport s = defaultSeam();
        Map<String, Object> payload = payloadOfBytes(targetBytes);
        assertThat(ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length).isEqualTo(targetBytes);
        s.register("search_artifacts", 65_536, in -> payload);
        JsonNode env = s.call("search_artifacts", Map.of());
        return "deferred".equals(env.path("status").asText());
    }

    @Test
    void explicitDirectNeverDefersEvenOverThresholdUnderAutoOn() throws Exception {
        MaddSeamTestSupport s = defaultSeam();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", List.of("a"));
        payload.put("blob", "x".repeat(40_000));
        s.register("search_artifacts", 262_144, in -> payload);
        // direct hard-bounds (no truncation needed here since 262144 limit) and never defers.
        String text = s.callText("search_artifacts", Map.of("deliveryPolicy", "direct"));
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void explicitDeferAlwaysDefersEvenUnderThreshold() throws Exception {
        MaddSeamTestSupport s = defaultSeam();
        Map<String, Object> payload = payloadOfBytes(500); // well under threshold.
        s.register("search_artifacts", 262_144, in -> payload);
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
    }

    @Test
    void fullCacheReadIsByteIdenticalAndExecutesHandlerExactlyOnce() throws Exception {
        MaddSeamTestSupport s = defaultSeam();
        AtomicInteger runs = new AtomicInteger();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", List.of("a", "b"));
        payload.put("blob", "x".repeat(40_000));
        s.register("search_artifacts", 262_144, in -> {
            runs.incrementAndGet();
            return payload;
        });

        JsonNode env = s.call("search_artifacts", Map.of()); // auto → defer.
        String handle = env.path("resultHandle").asText();
        String full = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(full).isEqualTo(ResponseJson.toJson(payload)); // FR-009.
        assertThat(runs.get()).as("handler ran exactly once across defer + full read (FR-016)").isEqualTo(1);
    }
}
