package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import io.effective.retrieval.mcp.tools.FindUnreferencedTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (FR-020/FR-021, 180 lesson: allow-list membership alone is inert) — with
 * {@code find_unreferenced} in {@code SUPPORTED_TOOLS}, an over-threshold page drives the REAL byte
 * seam ({@code ResponseJson.toJson(transportResult(...))} inside {@code callTool}) to a deferred
 * envelope with the discriminator + candidateStats; the cached bytes are fetchable losslessly via
 * {@code read_cached_result} (full + section slice); {@code hasSource} falls out false content-derived
 * (M-4); an under-threshold page is delivered direct byte-identical.
 */
class FindUnreferencedMaddDeferralTest {

    /** A realistic 191 payload built by the REAL tool mapper (so the seam sees production shape). */
    private static Map<String, Object> payload(int entries) {
        List<FindUnreferencedResult.Entry> list = new ArrayList<>();
        for (int i = 0; i < entries; i++) {
            String id = String.format("java.method:com.example.deep.pkg.Class%05d#methodName%05d()", i, i);
            list.add(new FindUnreferencedResult.Entry(id, "java.method", "methodName" + i,
                    "com.example.deep.pkg.Class" + i + "#methodName" + i, "org.example.module"));
        }
        FindUnreferencedResult result = new FindUnreferencedResult(FindUnreferencedResult.STATUS_OK,
                "no_incoming", "artifacts-1", "graph-1", "FRESH",
                new LinkedHashMap<>(Map.of("effectiveLimit", 200)), entries + 7, list, 7,
                "NEXT_CURSOR_TOKEN", "caveat text",
                new FindUnreferencedResult.Provenance(List.of("any"), List.of("java-source")),
                false, List.of());
        return FindUnreferencedTool.toPayload(result);
    }

    @Test
    void findUnreferencedIsAMaddSupportedTool() {
        assertThat(MaddDeliveryDecision.isSupported("find_unreferenced")).isTrue();
    }

    @Test
    void overThresholdPageDefersWithCandidateStatsAndNoSource() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> page = payload(200); // ~200 entries ≫ 32768 bytes.
        String canonicalBytes = ResponseJson.toJson(page);
        assertThat(canonicalBytes.length()).isGreaterThan(32_768); // the FR-020 premise is real.
        s.register("find_unreferenced", 262_144, in -> page);

        JsonNode env = s.call("find_unreferenced", Map.of("deliveryPolicy", "auto"));

        // The canonical inline envelope discriminator (FR-021).
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("resultHandle").asText()).startsWith("rh_");
        assertThat(env.path("snapshotId").asText()).isEqualTo("index:artifacts-1:graph-1");
        // candidateStats: the 191 branch (M-4 — the generic resultCounts reads NONE of these fields).
        JsonNode stats = env.path("meta").path("quality").path("candidateStats");
        assertThat(stats.path("totalMatched").asInt()).isEqualTo(207);
        assertThat(stats.path("returned").asInt()).isEqualTo(200);
        assertThat(stats.path("omittedCount").asInt()).isEqualTo(7);
        assertThat(stats.path("nextCursor").asText()).isEqualTo("NEXT_CURSOR_TOKEN");
        // hasSource=false falls out content-derived: identity entries carry no source/body keys.
        assertThat(env.path("meta").path("sourceCached").asBoolean()).isFalse();
        assertThat(env.path("meta").path("cacheMode").asText()).isEqualTo("payloadNoSource");
    }

    @Test
    void cachedResultIsFetchableLosslesslyAndSliceableBySection() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> page = payload(200);
        String expected = ResponseJson.toJson(page);
        s.register("find_unreferenced", 262_144, in -> page);

        JsonNode env = s.call("find_unreferenced", Map.of("deliveryPolicy", "auto"));
        String handle = env.path("resultHandle").asText();

        // Full fetch: the EXACT canonical bytes (execute-once, no re-run).
        String full = s.callText("read_cached_result", Map.of("resultHandle", handle));
        assertThat(full).isEqualTo(expected);

        // Section slice on a real top-level key of the 191 envelope.
        JsonNode sliced = s.call("read_cached_result",
                Map.of("resultHandle", handle, "include", List.of("provenance")));
        assertThat(sliced.path("provenance").path("evidenceLinkTypes").get(0).asText())
                .isEqualTo("any");
        assertThat(sliced.path("results").isMissingNode()).isTrue(); // the big section is dropped.
    }

    @Test
    void underThresholdPageIsDeliveredDirectByteIdentical() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> page = payload(3);
        s.register("find_unreferenced", 262_144, in -> page);

        String text = s.callText("find_unreferenced", Map.of("deliveryPolicy", "auto"));

        assertThat(text).isEqualTo(ResponseJson.toJson(page));
    }

    @Test
    void explicitDeferPolicyDefersEvenASmallPage() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("find_unreferenced", 262_144, in -> payload(2));

        JsonNode env = s.call("find_unreferenced", Map.of("deliveryPolicy", "defer"));

        assertThat(env.path("status").asText()).isEqualTo("deferred");
        assertThat(env.path("meta").path("quality").path("candidateStats").path("returned").asInt())
                .isEqualTo(2);
    }
}
