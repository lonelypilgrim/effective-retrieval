package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The deferred envelope shape, no-data invariant, and < 8 KiB bound (FR-017–FR-020). */
class DeferredDeliveryEnvelopeTest {

    @Test
    void deferredEnvelopeCarriesStatusHandleSnapshotMetaButNoData() {
        DeferredDeliveryEnvelope.SizeStats size = new DeferredDeliveryEnvelope.SizeStats(
                84_000, 32_768, 65_536, 21_000, true, true, false);
        ResultStats stats = new ResultStats(
                Map.of("total", 42, "returned", 10, "hasMore", true),
                Map.of("EXACT", 7), Map.of("withEvidence", 5), null, Map.of("overall", "HIGH"),
                List.of(Map.of("code", "retrieval.too_many_results", "severity", "WARN")),
                List.of(Map.of("suggestedPatch", Map.of("maxResults", 5))));
        Map<String, Object> env = DeferredDeliveryEnvelope.deferred(
                "rh_abc", "index:a-1:g-1", "search_artifacts", "auto",
                CacheMode.PAYLOAD_NO_SOURCE, false, size, stats);

        assertThat(env).containsEntry("status", "deferred");
        assertThat(env).containsEntry("resultHandle", "rh_abc");
        assertThat(env).containsEntry("snapshotId", "index:a-1:g-1");
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) env.get("meta");
        assertThat(meta).containsEntry("tool", "search_artifacts");
        assertThat(meta).containsEntry("deliveryPolicy", "auto");
        assertThat(meta).containsEntry("cacheMode", "payloadNoSource");
        assertThat(meta).containsEntry("sourceCached", false);
        assertThat(meta).containsKey("size").containsKey("result").containsKey("quality")
                .containsKey("diagnostics").containsKey("hints");
        // FR-020: NO result data key anywhere.
        assertThat(env).doesNotContainKey("data");
    }

    @Test
    void envelopeStaysUnder8KiBForALargeStatsSet() {
        DeferredDeliveryEnvelope.SizeStats size = new DeferredDeliveryEnvelope.SizeStats(
                2_000_000, 32_768, 65_536, 500_000, true, true, false);
        // A large but bounded diagnostics/hints set.
        java.util.List<Map<String, Object>> diags = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            diags.add(Map.of("code", "diag." + i, "severity", "INFO", "message", "message number " + i));
        }
        ResultStats stats = new ResultStats(Map.of("total", 99999, "returned", 50, "hasMore", true),
                Map.of("EXACT", 10, "STRONG", 20, "WEAK", 30), Map.of("withEvidence", 40), null, null,
                diags, List.of(Map.of("suggestedPatch", Map.of("maxResults", 5))));
        Map<String, Object> env = DeferredDeliveryEnvelope.deferred(
                "rh_big", "index:a-1:g-1", "search_artifacts", "auto",
                CacheMode.PAYLOAD_NO_SOURCE, false, size, stats);
        int bytes = ResponseJson.toJson(env).getBytes(StandardCharsets.UTF_8).length;
        assertThat(bytes).isLessThan(8 * 1024);
    }

    @Test
    void errorStatusEnvelopeCarriesSnapshotAndSuggestedFreshCallNoData() {
        Map<String, Object> env = DeferredDeliveryEnvelope.errorStatus(
                "stale", "rh_x", "index:a-2:g-1", "impact", "direct", null,
                Map.of("action", "re-run impact"), "generation changed");
        assertThat(env).containsEntry("status", "stale").containsEntry("snapshotId", "index:a-2:g-1");
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) env.get("meta");
        assertThat(meta).containsKey("suggestedFreshCall").containsKey("diagnostics");
        assertThat(env).doesNotContainKey("data");
    }
}
