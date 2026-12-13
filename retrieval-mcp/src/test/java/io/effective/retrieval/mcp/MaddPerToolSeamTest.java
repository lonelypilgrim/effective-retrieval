package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** FR-036: every supported tool flows through the ONE MADD seam; unsupported tools pass through. */
class MaddPerToolSeamTest {

    private Map<String, Object> big(String extraKey, Object extraVal) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "s");
        payload.put(extraKey, extraVal);
        payload.put("blob", "x".repeat(40_000));
        return payload;
    }

    // Feature 186 (FR-017/N2): reconciled to the live post-176 allow-list (dead trace_path/
    // trace_from_entrypoint/trace_from_table replaced by traverse/trace_boundary_flow). This test only
    // asserts isSupported recognition; the AUTHORITATIVE cross-surface invariant (every entry is a live
    // registered tool-roster name) lives in retrieval-tests MaddSupportedToolsConsistencyTest.
    @Test
    void allSupportedToolsAreRecognized() {
        for (String tool : List.of("search_artifacts", "search_source", "impact", "traverse",
                "trace_boundary_flow", "describe_artifact_structure",
                "recommend_tests", "assemble_fix_context", "assemble_related_context")) {
            assertThat(MaddDeliveryDecision.isSupported(tool)).as(tool).isTrue();
        }
        // Helper/non-navigation tools are NOT wrapped.
        assertThat(MaddDeliveryDecision.isSupported("get_architecture")).isFalse();
        assertThat(MaddDeliveryDecision.isSupported("read_cached_result")).isFalse();
        assertThat(MaddDeliveryDecision.isSupported("get_tool_docs")).isFalse();
    }

    @Test
    void impactOverThresholdDefersAndIsReadableFull() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = big("affected", List.of("java.method:A.x", "java.method:B.y"));
        s.register("impact", 262_144, in -> payload);
        JsonNode env = s.call("impact", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        String handle = env.path("resultHandle").asText();
        String full = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(full).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void unsupportedToolNeverDefersAndDeliversDirectly() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = big("overview", "big arch");
        s.register("get_architecture", 262_144, in -> payload);
        // Even over threshold, an unsupported (non-MADD) tool delivers directly (no deferral). Feature 266:
        // get_architecture is non-MADD, so deliveryPolicy is now an UNKNOWN key (rejected by the central seam;
        // see TraverseTraceMaddDeferralTest); a VALID call therefore omits it and still delivers directly.
        String text = s.callText("get_architecture", Map.of());
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void sourceBearingFixContextRecordsPayloadFullCacheMode() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "fix");
        payload.put("sourceFragments", List.of(Map.of("body", "x".repeat(40_000))));
        s.register("assemble_fix_context", 262_144, in -> payload);
        JsonNode env = s.call("assemble_fix_context", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("meta").path("cacheMode").asText()).isEqualTo("payloadFull");
        assertThat(env.path("meta").path("sourceCached").asBoolean()).isTrue();
    }

    @Test
    void noSourcePayloadRecordsPayloadNoSourceCacheMode() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = big("results", List.of("a", "b"));
        s.register("search_artifacts", 262_144, in -> payload);
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("meta").path("cacheMode").asText()).isEqualTo("payloadNoSource");
        assertThat(env.path("meta").path("sourceCached").asBoolean()).isFalse();
    }

    @Test
    void metaSizeBytesMatchesUtf8LengthForMultiByteContent() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = big("note", "héllo wörld ".repeat(4_000)); // multi-byte chars.
        int exact = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        s.register("search_source", 262_144, in -> payload);
        JsonNode env = s.call("search_source", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("meta").path("size").path("bytes").asInt()).isEqualTo(exact);
    }
}
