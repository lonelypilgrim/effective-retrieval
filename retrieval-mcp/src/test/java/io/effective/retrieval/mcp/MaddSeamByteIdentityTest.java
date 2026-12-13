package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 186 (C1, re-pointed from the pre-176 {@code trace_path} fixture): the byte-identity invariant
 * (179 FR-009) for the two LIVE trace tools now in {@code SUPPORTED_TOOLS} — {@code traverse} and
 * {@code trace_boundary_flow}. A deferred call's {@code read_cached_result(delivery=full)} bytes MUST be
 * byte-identical to a direct (non-deferred) execution of the same call, with the handler executed exactly
 * once (execute-once, 179 FR-007/FR-009).
 *
 * <p>ARCHITECTURAL NOTE (C1): post-176 NO live MADD-eligible tool is {@code transportResult}-rewritten —
 * the rewrite set is {@code trace_path} + status tools, and NONE of those are in {@code SUPPORTED_TOOLS}
 * (the live trace tools {@code traverse}/{@code trace_boundary_flow} pass through {@code transportResult}
 * unrewritten). So the original "transform-trap" subject (a gateway-seam cache storing the PRE-rewrite
 * object) is STRUCTURALLY ABSENT here. If a {@code transportResult}-rewritten tool is ever added to the
 * allow-list, RE-ADD a transform-trap assertion that the CACHED bytes equal the TRANSFORMED bytes (not
 * the raw object) — see the git history of this file for the prior {@code trace_path}/TracePathRenderer
 * form.
 */
class MaddSeamByteIdentityTest {

    /** A traverse wire payload big enough to exceed the 32768 deferral threshold, under the 262144 bound. */
    private Map<String, Object> traversePayload() {
        List<Map<String, Object>> data = new java.util.ArrayList<>();
        for (int i = 0; i < 300; i++) {
            Map<String, Object> path = new LinkedHashMap<>();
            path.put("artifactIds", List.of("java.method:A.m" + i, "java.method:B.n" + i));
            path.put("linkTypes", List.of("calls"));
            path.put("hopCount", 1);
            path.put("totalConfidence", 0.9);
            data.add(path);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", "traverse:FRESH");
        payload.put("data", data);
        payload.put("summary", data.size() + " path(s) found; complete.");
        payload.put("truncated", false);
        payload.put("diagnostics", List.of());
        payload.put("freshness", "FRESH");
        return payload;
    }

    /** A trace_boundary_flow wire payload (shared trace envelope) over the deferral threshold. */
    private Map<String, Object> boundaryFlowPayload() {
        List<Map<String, Object>> flows = new java.util.ArrayList<>();
        for (int i = 0; i < 300; i++) {
            flows.add(Map.of("from", "http.endpoint:/r" + i, "to", "db.table:T" + i, "via", "service"));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("flows", flows);
        payload.put("pageInfo", Map.of("total", 300, "returned", 300, "hasMore", false, "omittedCount", 0));
        payload.put("responseConfidence", Map.of("countsByBand", Map.of("STRONG", 200, "MODERATE", 100)));
        payload.put("truncated", false);
        return payload;
    }

    @Test
    void traverseDirectVsCachedFullAreByteIdenticalAndExecuteOnce() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = traversePayload();
        String expectedCanonical = ResponseJson.toJson(payload);
        AtomicInteger executions = new AtomicInteger();
        s.register("traverse", 262_144, in -> {
            executions.incrementAndGet();
            return payload;
        });

        JsonNode env = s.call("traverse", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(executions.get()).isEqualTo(1);
        String handle = env.path("resultHandle").asText();
        assertThat(env.path("meta").path("size").path("bytes").asInt())
                .isEqualTo(expectedCanonical.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);

        String fullText = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(fullText).isEqualTo(expectedCanonical);
        // The full read does NOT re-invoke the handler (execute-once).
        assertThat(executions.get()).isEqualTo(1);
    }

    @Test
    void traceBoundaryFlowDirectVsCachedFullAreByteIdenticalAndExecuteOnce() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = boundaryFlowPayload();
        String expectedCanonical = ResponseJson.toJson(payload);
        AtomicInteger executions = new AtomicInteger();
        s.register("trace_boundary_flow", 262_144, in -> {
            executions.incrementAndGet();
            return payload;
        });

        JsonNode env = s.call("trace_boundary_flow", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(executions.get()).isEqualTo(1);
        String handle = env.path("resultHandle").asText();
        assertThat(env.path("meta").path("size").path("bytes").asInt())
                .isEqualTo(expectedCanonical.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);

        String fullText = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(fullText).isEqualTo(expectedCanonical);
        assertThat(executions.get()).isEqualTo(1);
    }

    /**
     * Feature 186 (post-impl critique D4): retained from the pre-re-point form — the SOLE guard on the
     * still-LIVE {@code transportResult} status-record conversion ({@code McpServerMain} status branch).
     * {@code index_status} returns a raw {@code RetrievalStatus} record; {@code transportResult} converts
     * it via {@code statusPayload} BEFORE serialization. {@code index_status} is NOT a MADD-supported tool,
     * so it delivers directly — assert the serialized wire carries the CONVERTED Map (no raw-record leak).
     * This branch is unrelated to the allow-list reconcile but its only coverage rode on this file; keep it.
     */
    @Test
    void statusToolRewriteCapturedPostTransportResult() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        io.effective.retrieval.core.api.model.RetrievalStatus status =
                new io.effective.retrieval.core.api.model.RetrievalStatus("a-1", "g-1", "FRESH", List.of());
        s.register("index_status", 262_144, in -> status);
        String text = s.callText("index_status", Map.of());
        assertThat(text).contains("artifactGenerationId");
    }
}
