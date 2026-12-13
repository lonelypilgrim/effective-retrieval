package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** FR-007/FR-008: the handler runs EXACTLY ONCE across the original deferral and N reads. */
class MaddExecuteOnceTest {

    private Map<String, Object> bigPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "r");
        payload.put("results", java.util.List.of(Map.of("id", "a")));
        payload.put("pageInfo", Map.of("total", 1, "returned", 1, "hasMore", false));
        payload.put("blob", "x".repeat(40_000));
        return payload;
    }

    @Test
    void handlerExecutesOnceAcrossDeferralAndMultipleReads() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        AtomicInteger executions = new AtomicInteger();
        Map<String, Object> payload = bigPayload();
        s.register("search_artifacts", 262_144, in -> {
            executions.incrementAndGet();
            return payload;
        });

        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        String handle = env.path("resultHandle").asText();
        assertThat(executions.get()).isEqualTo(1);

        // Multiple reads: full, summary, section — NONE re-executes the handler.
        s.call("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        s.call("read_cached_result", Map.of("resultHandle", handle, "delivery", "summary"));
        s.call("read_cached_result", Map.of("resultHandle", handle,
                "include", java.util.List.of("pageInfo")));
        assertThat(executions.get()).isEqualTo(1);
    }

    @Test
    void cachedBytesReusedNotReserializedAcrossReads() throws Exception {
        // Two full reads return byte-identical content (the stored byte[] is the single source).
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("search_artifacts", 262_144, in -> bigPayload());
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        String handle = env.path("resultHandle").asText();
        String first = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        String second = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(first).isEqualTo(second);
    }
}
