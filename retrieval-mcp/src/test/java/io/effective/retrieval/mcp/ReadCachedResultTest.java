package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.MaddConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** read_cached_result: full/truncated/stale/expired/not_found/include/summary + the validation chain. */
class ReadCachedResultTest {

    private Map<String, Object> fixContextPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "fix context");
        payload.put("testView", Map.of("coverageGap", 3, "tests", List.of("T1", "T2")));
        payload.put("risk", Map.of("overall", "MEDIUM"));
        payload.put("sourceFragments", List.of(Map.of("body", "x".repeat(40_000))));
        return payload;
    }

    private String defer(MaddSeamTestSupport s, String tool, Object payload) throws Exception {
        s.register(tool, 262_144, in -> payload);
        JsonNode env = s.call(tool, Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        return env.path("resultHandle").asText();
    }

    @Test
    void fullDeliveryServesByteIdenticalCachedBytes() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> payload = fixContextPayload();
        String handle = defer(s, "assemble_fix_context", payload);
        String text = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        assertThat(text).isEqualTo(ResponseJson.toJson(payload));
    }

    @Test
    void fullDeliveryOverHardBoundReturnsDeliveredTruncatedWithOriginalSize() throws Exception {
        // Tool with a tiny hard bound so the cached payload exceeds it on read.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        // search_source result is a List so the truncator can bound it; hard bound 2000, payload ~9KB.
        List<String> payload = List.of("a".repeat(3_000), "b".repeat(3_000), "c".repeat(3_000));
        s.register("search_source", 2_000, in -> payload);
        JsonNode env = s.call("search_source", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        String handle = env.path("resultHandle").asText();
        int originalBytes = env.path("meta").path("size").path("bytes").asInt();

        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        // The seam truncator bounds the cached object → bounded-response framing with original size.
        assertThat(read.path("truncated").asBoolean()).isTrue();
        assertThat(read.path("truncation").path("measuredOriginalSize").asInt()).isEqualTo(originalBytes);
    }

    @Test
    void payloadNoSourceFullReadNeverFabricatesSourceFields() throws Exception {
        // FR-028: a PAYLOAD_NO_SOURCE entry caches a full result that contained no source. A FULL
        // read serves the EXACT cached bytes — it must NEVER synthesize/invent source fields
        // (sourceFragments / source / body / sourceBody) that were absent from the cached payload.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> noSourcePayload = new LinkedHashMap<>();
        noSourcePayload.put("summary", "no-source fix context");
        noSourcePayload.put("testView", Map.of("coverageGap", 7));
        noSourcePayload.put("risk", Map.of("overall", "LOW"));
        // Pad to comfortably exceed the defer threshold WITHOUT introducing any source field.
        noSourcePayload.put("notes", List.of("note ".repeat(8_000)));

        s.register("assemble_fix_context", 262_144, in -> noSourcePayload);
        JsonNode env = s.call("assemble_fix_context", Map.of("deliveryPolicy", "defer"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        // The entry is disclosed as no-source (no fabrication on the way IN either).
        assertThat(env.path("meta").path("cacheMode").asText()).isEqualTo("payloadNoSource");
        String handle = env.path("resultHandle").asText();

        String text = s.callText("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));
        // Byte-identical to the cached canonical bytes...
        assertThat(text).isEqualTo(ResponseJson.toJson(noSourcePayload));
        // ...and structurally free of any source field — none was cached, none is invented.
        assertThat(text).doesNotContain("sourceFragments");
        assertThat(text).doesNotContain("\"source\"");
        assertThat(text).doesNotContain("\"sourceBody\"");
        assertThat(text).doesNotContain("\"body\"");
    }

    @Test
    void includeSlicesNamedTopLevelSectionOnly() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "assemble_fix_context", fixContextPayload());
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle,
                "include", List.of("testView")));
        assertThat(read.has("testView")).isTrue();
        assertThat(read.path("testView").path("coverageGap").asInt()).isEqualTo(3);
        // Other top-level data sections are sliced out.
        assertThat(read.has("sourceFragments")).isFalse();
        assertThat(read.has("risk")).isFalse();
    }

    @Test
    void includeAbsentSectionReturnsUnsupportedDelivery() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "assemble_fix_context", fixContextPayload());
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle,
                "include", List.of("notARealSection")));
        assertThat(read.path("status").asText()).isEqualTo("unsupported_delivery");
        assertThat(read.path("meta").has("suggestedFreshCall")).isTrue();
    }

    @Test
    void summaryStripsSourceHeavyFields() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "assemble_fix_context", fixContextPayload());
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle, "delivery", "summary"));
        assertThat(read.has("sourceFragments")).isFalse();
        assertThat(read.has("testView")).isTrue();
    }

    @Test
    void unknownHandleReturnsNotFound() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", "rh_unknown"));
        assertThat(read.path("status").asText()).isEqualTo("not_found");
        assertThat(read.has("blob")).isFalse();
    }

    @Test
    void expiredHandleReturnsExpiredNoPayload() throws Exception {
        MaddConfig config = new MaddConfig(32_768, 64, 32L * 1024 * 1024, 1_000, 5_000, true);
        MaddSeamTestSupport s = new MaddSeamTestSupport(config);
        String handle = defer(s, "assemble_fix_context", fixContextPayload());
        // Advance the clock past the TTL.
        s.clock.set(1_000_000L);
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(read.path("status").asText()).isEqualTo("expired");
        assertThat(read.has("testView")).isFalse();
    }

    @Test
    void staleOnArtifactGenerationChange() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts", fixContextPayload());
        s.artifactGen = "artifacts-2"; // reindex.
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(read.path("status").asText()).isEqualTo("stale");
        assertThat(read.path("meta").has("suggestedFreshCall")).isTrue();
    }

    @Test
    void staleOnGraphGenerationChangeOnly() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "impact", fixContextPayload());
        s.graphGen = "graph-2"; // graph-only reindex (invalidate-on-either, FR-031).
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(read.path("status").asText()).isEqualTo("stale");
    }

    @Test
    void staleOnBindingSwitch() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts", fixContextPayload());
        s.binding = "/other-project";
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(read.path("status").asText()).isEqualTo("stale");
    }

    @Test
    void detailLevelKeyRejectedOnReadTool() throws Exception {
        // FIX 3: ONE shaping vocabulary — delivery, not detailLevel — on the read tool.
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts", fixContextPayload());
        JsonNode read = s.call("read_cached_result", Map.of("resultHandle", handle, "detailLevel", "summary"));
        assertThat(read.path("error").asText()).isEqualTo("invalid_parameters");
        assertThat(read.path("message").asText()).contains("detailLevel");
    }

    @Test
    void snapshotIdStampedOnEveryEnvelope() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        String handle = defer(s, "search_artifacts", fixContextPayload());
        // deferred envelope carried snapshotId; the not_found error envelope also carries it.
        JsonNode nf = s.call("read_cached_result", Map.of("resultHandle", "rh_missing"));
        assertThat(nf.path("snapshotId").asText()).isEqualTo("index:artifacts-1:graph-1");
        assertThat(handle).startsWith("rh_");
    }
}
