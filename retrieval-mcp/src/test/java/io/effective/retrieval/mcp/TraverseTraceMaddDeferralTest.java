package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 186 (US1/US3, FR-002/008/010/011/012/016) — the two live trace tools {@code traverse} and
 * {@code trace_boundary_flow} are now allow-listed, so their large payloads defer through MADD under an
 * explicit {@code deliveryPolicy=defer}, carrying NON-DEGENERATE stats, and are fetchable losslessly.
 * Driven through the REAL {@code callTool} seam via {@link MaddSeamTestSupport}; fixtures match each
 * tool's actual compact wire shape (traverse: data/truncated/List&lt;String&gt; diagnostics, no
 * pageInfo/responseConfidence — trace_boundary_flow: the shared trace envelope pageInfo +
 * responseConfidence.countsByBand).
 */
class TraverseTraceMaddDeferralTest {

    // ---- traverse wire-shape fixtures ----------------------------------------------------------

    /** A multi-path, multi-hop, truncated traverse payload comfortably over the 32768 defer threshold. */
    private Map<String, Object> traversePayload(boolean truncated, List<String> diagnostics, int padPaths) {
        List<Map<String, Object>> data = new ArrayList<>();
        // Path with hopCount 3 (the max), then one with hopCount 2.
        data.add(traversePath(3, 0));
        data.add(traversePath(2, 1));
        for (int i = 0; i < padPaths; i++) {
            data.add(traversePath(1, i + 2));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", "traverse:FRESH");
        payload.put("data", data);
        payload.put("summary", data.size() + " path(s) found.");
        payload.put("truncated", truncated);
        payload.put("diagnostics", diagnostics);
        payload.put("freshness", "FRESH");
        return payload;
    }

    private Map<String, Object> traversePath(int hopCount, int seq) {
        Map<String, Object> path = new LinkedHashMap<>();
        // Distinct per-path content so the canonical compaction (feature 130 value de-dup) cannot
        // collapse the payload below the deferral threshold.
        path.put("artifactIds", List.of("java.method:A.x" + seq, "java.method:B.y" + seq,
                "pad" + seq + "_" + Integer.toString(seq).repeat(2_000)));
        path.put("linkTypes", List.of("calls", "calls"));
        path.put("hopCount", hopCount);
        path.put("totalConfidence", 0.8 + seq * 0.0001);
        return path;
    }

    private Map<String, Object> emptyTraversePayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", "traverse:FRESH");
        payload.put("data", List.of());
        payload.put("summary", "0 path(s) found; complete.");
        payload.put("truncated", false);
        payload.put("diagnostics", List.of("no_path_within_bounds"));
        payload.put("freshness", "FRESH");
        payload.put("pad", "x".repeat(40_000)); // exceed the defer threshold without any path.
        return payload;
    }

    // ---- trace_boundary_flow wire-shape fixtures -----------------------------------------------

    private Map<String, Object> boundaryFlowPayload(int total) {
        List<Map<String, Object>> flows = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            flows.add(Map.of("from", "http.endpoint:/r" + i, "to", "db.table:T" + i, "via", "service"));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("flows", flows);
        payload.put("pageInfo", Map.of("total", total, "returned", total, "hasMore", false, "omittedCount", 0));
        payload.put("responseConfidence", Map.of("countsByBand", Map.of("STRONG", 200, "MODERATE", 100)));
        payload.put("truncated", false);
        return payload;
    }

    private Map<String, Object> emptyBoundaryFlowPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("flows", List.of());
        payload.put("pageInfo", Map.of("total", 0, "returned", 0, "hasMore", false, "omittedCount", 0));
        payload.put("responseConfidence", Map.of("countsByBand", Map.of()));
        payload.put("truncated", false);
        payload.put("diagnostics", List.of(Map.of("code", "no_path_within_bounds", "severity", "info")));
        payload.put("pad", "x".repeat(40_000));
        return payload;
    }

    // ---- US1: deferral ------------------------------------------------------------------------

    @Test
    void traverseOverThresholdDefersWithHandleAndNoData() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("traverse", 262_144, in -> traversePayload(true, List.of(), 20));
        JsonNode env = s.call("traverse", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("resultHandle").asText()).startsWith("rh_");
        // The deferred envelope omits the result data array entirely (only a handle + meta).
        assertThat(env.has("data")).isFalse();
        // meta.size.bytes reports the EXACT original (large) payload size.
        Map<String, Object> payload = traversePayload(true, List.of(), 20);
        int exactOriginal = ResponseJson.toJson(payload).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        assertThat(env.path("meta").path("size").path("bytes").asInt()).isEqualTo(exactOriginal);
        assertThat(exactOriginal).isGreaterThan(32_768); // over the direct-delivery threshold.
        // The emitted ENVELOPE itself is bounded under 8 KiB (RC-006 / US1).
        String envText = s.callText("traverse", Map.of("deliveryPolicy", "defer"));
        assertThat(envText.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThan(8 * 1024);
    }

    @Test
    void traceBoundaryFlowOverThresholdDefersWithHandleAndNoData() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("trace_boundary_flow", 262_144, in -> boundaryFlowPayload(600));
        JsonNode env = s.call("trace_boundary_flow", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("resultHandle").asText()).startsWith("rh_");
        assertThat(env.has("flows")).isFalse();
        assertThat(env.path("meta").path("size").path("bytes").asInt()).isGreaterThan(8 * 1024);
        String envText = s.callText("trace_boundary_flow", Map.of("deliveryPolicy", "defer"));
        assertThat(envText.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThan(8 * 1024);
    }

    @Test
    void traverseUnderThresholdDeliversDirectByteIdentical() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", "traverse:FRESH");
        payload.put("data", List.of(Map.of("artifactIds", List.of("a", "b"), "linkTypes", List.of("calls"),
                "hopCount", 1, "totalConfidence", 0.9)));
        payload.put("summary", "1 path(s) found; complete.");
        payload.put("truncated", false);
        payload.put("diagnostics", List.of());
        payload.put("freshness", "FRESH");
        s.register("traverse", 262_144, in -> payload);
        String text = s.callText("traverse", Map.of("deliveryPolicy", "direct"));
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
    }

    // ---- US3: non-degenerate stats ------------------------------------------------------------

    @Test
    void traverseDeferredStatsCarryPathsMaxHopTruncatedDiagnosticsCount() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        // 2 base paths (hopCount 3,2) + 20 padded (hopCount 1) = 22 paths, max hop 3, truncated, 2 diags.
        s.register("traverse", 262_144,
                in -> traversePayload(true, List.of("budget_hint", "depth_hint"), 20));
        JsonNode env = s.call("traverse", Map.of("deliveryPolicy", "defer"));
        JsonNode cs = env.path("meta").path("quality").path("candidateStats");
        assertThat(cs.path("paths").asInt()).isEqualTo(22);
        assertThat(cs.path("maxHopCount").asInt()).isEqualTo(3);
        assertThat(cs.path("truncated").asBoolean()).isTrue();
        assertThat(cs.path("diagnosticsCount").asInt()).isEqualTo(2);
    }

    @Test
    void traverseStringDiagnosticsDoNotPopulateCodedDiagnosticsBlock() throws Exception {
        // FR-011: the List<String> traverse diagnostics must NOT be mis-read by the generic
        // [{code,severity,message}] diagnostics path — it stays INERT (no diagnostics block). The honest
        // count is surfaced only via candidateStats.diagnosticsCount.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("traverse", 262_144, in -> traversePayload(false, List.of("a", "b", "c"), 20));
        JsonNode env = s.call("traverse", Map.of("deliveryPolicy", "defer"));
        // The generic object-array diagnostics block (meta.diagnostics) is absent — each String element
        // yields an empty {code,severity,message} map, which is dropped.
        assertThat(env.path("meta").has("diagnostics")).isFalse();
        assertThat(env.path("meta").path("quality").path("candidateStats").path("diagnosticsCount").asInt())
                .isEqualTo(3);
    }

    @Test
    void traverseZeroPathResultDefersWellFormedWithOmittedMaxHop() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("traverse", 262_144, in -> emptyTraversePayload());
        JsonNode env = s.call("traverse", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        JsonNode cs = env.path("meta").path("quality").path("candidateStats");
        assertThat(cs.path("paths").asInt()).isEqualTo(0);
        // maxHopCount is OMITTED entirely when there are zero paths (no max-of-empty, FR-021).
        assertThat(cs.has("maxHopCount")).isFalse();
        assertThat(cs.path("truncated").asBoolean()).isFalse();
        assertThat(cs.path("diagnosticsCount").asInt()).isEqualTo(1);
    }

    @Test
    void traceBoundaryFlowDeferredStatsCarryResultCountsAndBands() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("trace_boundary_flow", 262_144, in -> boundaryFlowPayload(600));
        JsonNode env = s.call("trace_boundary_flow", Map.of("deliveryPolicy", "defer"));
        // result counts flow through the generic resultCounts path → meta.result.
        JsonNode result = env.path("meta").path("result");
        assertThat(result.path("total").asInt()).isEqualTo(600);
        assertThat(result.path("returned").asInt()).isEqualTo(600);
        assertThat(result.path("hasMore").asBoolean()).isFalse();
        assertThat(result.path("omittedCount").asInt()).isEqualTo(0);
        // confidence bands flow through the generic confidenceBands path → meta.quality.confidenceBands.
        JsonNode bands = env.path("meta").path("quality").path("confidenceBands");
        assertThat(bands.path("STRONG").asInt()).isEqualTo(200);
        assertThat(bands.path("MODERATE").asInt()).isEqualTo(100);
    }

    @Test
    void traceBoundaryFlowHonestEmptyResultDefersWellFormed() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("trace_boundary_flow", 262_144, in -> emptyBoundaryFlowPayload());
        JsonNode env = s.call("trace_boundary_flow", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        JsonNode result = env.path("meta").path("result");
        assertThat(result.path("total").asInt()).isEqualTo(0);
        assertThat(result.path("returned").asInt()).isEqualTo(0);
        // Empty countsByBand → no confidenceBands block (degenerate map dropped).
        assertThat(env.path("meta").path("quality").has("confidenceBands")).isFalse();
    }

    // ---- US3-3: cacheMode / sourceCached ------------------------------------------------------

    @Test
    void bothTraceToolsRecordPayloadNoSourceAndSourceCachedFalse() throws Exception {
        MaddSeamTestSupport s1 = new MaddSeamTestSupport();
        s1.register("traverse", 262_144, in -> traversePayload(true, List.of("x"), 20));
        JsonNode tEnv = s1.call("traverse", Map.of("deliveryPolicy", "defer"));
        assertThat(tEnv.path("meta").path("cacheMode").asText()).isEqualTo("payloadNoSource");
        assertThat(tEnv.path("meta").path("sourceCached").asBoolean()).isFalse();
        String tHandle = tEnv.path("resultHandle").asText();
        String tFull = s1.callText("read_cached_result", Map.of("resultHandle", tHandle, "delivery", "full"));
        assertThat(tFull).doesNotContain("sourceFragments");
        assertThat(tFull).doesNotContain("\"source\"");
        assertThat(tFull).doesNotContain("\"body\"");

        MaddSeamTestSupport s2 = new MaddSeamTestSupport();
        s2.register("trace_boundary_flow", 262_144, in -> boundaryFlowPayload(600));
        JsonNode bEnv = s2.call("trace_boundary_flow", Map.of("deliveryPolicy", "defer"));
        assertThat(bEnv.path("meta").path("cacheMode").asText()).isEqualTo("payloadNoSource");
        assertThat(bEnv.path("meta").path("sourceCached").asBoolean()).isFalse();
        String bHandle = bEnv.path("resultHandle").asText();
        String bFull = s2.callText("read_cached_result", Map.of("resultHandle", bHandle, "delivery", "full"));
        assertThat(bFull).doesNotContain("\"source\"");
        assertThat(bFull).doesNotContain("\"body\"");
    }

    // ---- FR-016: graph-generation invalidation -------------------------------------------------

    @Test
    void traceHandleInvalidatesOnGraphGenerationChange() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("traverse", 262_144, in -> traversePayload(true, List.of("x"), 20));
        JsonNode env = s.call("traverse", Map.of("deliveryPolicy", "defer"));
        String handle = env.path("resultHandle").asText();
        s.graphGen = "graph-2"; // graph-only reindex (trace results depend on the graph snapshot).
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(read.path("status").asText()).isEqualTo("stale");
        assertThat(read.path("meta").has("suggestedFreshCall")).isTrue();
    }

    // ---- Edge: no broadening ------------------------------------------------------------------

    @Test
    void unsupportedToolStillPassesThroughNoDefer() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("overview", "big arch");
        payload.put("blob", "x".repeat(40_000));
        s.register("get_architecture", 262_144, in -> payload);
        // A non-MADD tool returns its payload DIRECTLY (no defer) for a VALID call.
        String text = s.callText("get_architecture", Map.of());
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void nonMaddToolNowRejectsDeliveryPolicyAsUnknownParameter() throws Exception {
        // Feature 266 (US3): get_architecture is NOT MADD-supported, so deliveryPolicy is an UNKNOWN key. The
        // central seam now rejects it (previously it was silently ignored) with the consistent envelope.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("overview", "big arch");
        s.register("get_architecture", 262_144, in -> payload);
        JsonNode env = s.call("get_architecture", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(env.path("tool").textValue()).isEqualTo("get_architecture");
        assertThat(env.path("message").textValue()).contains("deliveryPolicy");
    }
}
