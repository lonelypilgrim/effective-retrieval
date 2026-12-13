package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 187 (179-FU) US3 — real-tool section-key sliceability through the REAL
 * {@code callTool}/{@code read_cached_result} seam (NOT the synthetic keys the 179 scorecard used).
 * For each sliceable deferring tool an over-threshold payload carrying that tool's UNCONDITIONALLY
 * present top-level key (R7: a key in the tool's direct {@code required} array — never a conditional
 * one) is deferred, then {@code read_cached_result(handle, include=[<key>])} is asserted to retain
 * EXACTLY {requested key} + scaffolding ({@code snapshotId},{@code meta}) and nothing else, with the
 * handler NOT re-run (FR-008/FR-016). An absent section → {@code unsupported_delivery} (FR-010).
 *
 * <p>{@code traverse} proves its real {@code data} key slices; {@code trace_boundary_flow} is
 * documented FULL-FETCH-ONLY (186 FR-013) — any {@code include} key → {@code unsupported_delivery},
 * no fabricated section, sliceability satisfied by full-fetch losslessness.
 */
class MaddRealKeySliceabilityTest {

    /** Tool → its R7 unconditionally-present sliceable top-level key. */
    private static final Map<String, String> SLICEABLE_KEY = new LinkedHashMap<>();

    static {
        SLICEABLE_KEY.put("search_artifacts", "data");
        SLICEABLE_KEY.put("search_source", "hits");
        SLICEABLE_KEY.put("impact", "impacted");
        SLICEABLE_KEY.put("describe_artifact_structure", "sections");
        SLICEABLE_KEY.put("recommend_tests", "directEvidenceTests");
        SLICEABLE_KEY.put("assemble_fix_context", "callers");
        SLICEABLE_KEY.put("assemble_related_context", "rankedResources");
        SLICEABLE_KEY.put("traverse", "data");
        SLICEABLE_KEY.put("explain_stack_trace", "frames"); // Feature 193 (FR-031).
    }

    /** Builds a >32768 B payload carrying the sliceable key plus extra top-level sections to slice away. */
    private Map<String, Object> overThresholdPayload(String sliceKey) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(sliceKey, List.of("v1", "v2"));
        payload.put("summary", "s");
        payload.put("extraSectionA", Map.of("note", "drop me"));
        payload.put("extraSectionB", List.of("also", "drop"));
        payload.put("blob", "x".repeat(40_000)); // pushes well over the 32768 threshold.
        return payload;
    }

    @Test
    void everySliceableToolRetainsExactlyTheRequestedKeyPlusScaffolding() throws Exception {
        for (Map.Entry<String, String> e : SLICEABLE_KEY.entrySet()) {
            String tool = e.getKey();
            String key = e.getValue();
            MaddSeamTestSupport s = new MaddSeamTestSupport();
            AtomicInteger runs = new AtomicInteger();
            Map<String, Object> payload = overThresholdPayload(key);
            s.register(tool, 262_144, in -> {
                runs.incrementAndGet();
                return payload;
            });

            JsonNode env = s.call(tool, Map.of("deliveryPolicy", "auto"));
            assertThat(env.path("status").asText()).as("%s defers over threshold", tool).isEqualTo("deferred");
            String handle = env.path("resultHandle").asText();

            JsonNode slice = s.call("read_cached_result", Map.of("resultHandle", handle, "include", List.of(key)));

            // Exactly {requested key} ∪ ({snapshotId,meta} ∩ present). The payload has no snapshotId/meta
            // top-level key, so the slice is exactly {key}.
            java.util.List<String> sliceKeys = new java.util.ArrayList<>();
            slice.fieldNames().forEachRemaining(sliceKeys::add);
            assertThat(sliceKeys).as("%s slice retains only the requested key", tool).containsExactly(key);
            assertThat(slice.path(key).isArray()).isTrue();
            assertThat(slice.has("extraSectionA")).as("%s drops unrequested sections", tool).isFalse();
            assertThat(slice.has("blob")).isFalse();

            // FR-016: the handler ran exactly once (defer) — the read served from cache, no re-run.
            assertThat(runs.get()).as("%s handler ran exactly once (no re-run on read)", tool).isEqualTo(1);
        }
    }

    @Test
    void sliceRetainsScaffoldingWhenPayloadCarriesSnapshotIdAndMeta() throws Exception {
        // R7/FR-008: SCAFFOLDING (snapshotId, meta) is retained ON TOP of the requested section when
        // those keys are present in the cached payload.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("data", List.of("a", "b"));
        payload.put("snapshotId", "index:art-1:graph-1");
        payload.put("meta", Map.of("k", "v"));
        payload.put("dropMe", "x".repeat(40_000));
        s.register("search_artifacts", 262_144, in -> payload);
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        String handle = env.path("resultHandle").asText();

        JsonNode slice = s.call("read_cached_result", Map.of("resultHandle", handle, "include", List.of("data")));
        java.util.List<String> sliceKeys = new java.util.ArrayList<>();
        slice.fieldNames().forEachRemaining(sliceKeys::add);
        assertThat(sliceKeys).containsExactlyInAnyOrder("data", "snapshotId", "meta");
        assertThat(slice.has("dropMe")).isFalse();
    }

    @Test
    void unknownSectionIncludeReturnsUnsupportedDelivery() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = overThresholdPayload("data");
        s.register("search_artifacts", 262_144, in -> payload);
        JsonNode env = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        String handle = env.path("resultHandle").asText();

        JsonNode slice = s.call("read_cached_result",
                Map.of("resultHandle", handle, "include", List.of("__not_a_section__")));
        assertThat(slice.path("status").asText()).isEqualTo("unsupported_delivery");
        // names the missing section.
        assertThat(slice.path("meta").path("diagnostics").get(0).path("message").asText())
                .contains("__not_a_section__");
        assertThat(slice.path("meta").has("suggestedFreshCall")).isTrue();
    }

    @Test
    void traverseSlicesItsRealDataKey() throws Exception {
        // traverse is effectively full-fetch (186 FR-013) but its real `data` key IS sliceable
        // (no fabrication): prove the slice works and is lossless via full-fetch.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = overThresholdPayload("data");
        s.register("traverse", 262_144, in -> payload);
        JsonNode env = s.call("traverse", Map.of("deliveryPolicy", "auto"));
        String handle = env.path("resultHandle").asText();

        JsonNode slice = s.call("read_cached_result", Map.of("resultHandle", handle, "include", List.of("data")));
        assertThat(slice.path("data").isArray()).isTrue();
        // Full-fetch is byte-lossless.
        String full = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(full).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void traceBoundaryFlowIsFullFetchOnlyAndAnyIncludeIsUnsupported() throws Exception {
        // 186 FR-013: trace_boundary_flow has no stable section keys → FULL-FETCH-ONLY. We do NOT
        // fabricate a section. Full-fetch is lossless; any include key → unsupported_delivery.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("pageInfo", Map.of("returned", 1));
        payload.put("truncated", false);
        payload.put("blob", "x".repeat(40_000));
        s.register("trace_boundary_flow", 262_144, in -> payload);
        JsonNode env = s.call("trace_boundary_flow", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        String handle = env.path("resultHandle").asText();

        // Full-fetch is byte-lossless.
        String full = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(full).isEqualTo(ResponseJson.toJson(payload));
        // No task-relevant section key exists to slice → any include is unsupported.
        JsonNode slice = s.call("read_cached_result",
                Map.of("resultHandle", handle, "include", List.of("flow")));
        assertThat(slice.path("status").asText()).isEqualTo("unsupported_delivery");
    }
}
