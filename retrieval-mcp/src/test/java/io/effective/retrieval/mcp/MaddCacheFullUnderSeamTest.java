package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.madd.MaddConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Cache-full eviction observed through the real seam: an evicted handle reads as not_found. */
class MaddCacheFullUnderSeamTest {

    private Map<String, Object> big(int i) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("summary", "s" + i);
        p.put("blob", "x".repeat(40_000));
        return p;
    }

    @Test
    void oldestHandleEvictsAndReadsNotFoundWhenCacheFull() throws Exception {
        // maxEntries=2 so the third deferral evicts the first.
        MaddConfig config = new MaddConfig(32_768, 2, 1_000_000_000L, 300_000, 900_000, true);
        MaddSeamTestSupport s = new MaddSeamTestSupport(config);
        s.register("search_artifacts", 262_144, in -> big((int) (s.clock.get() % 7)));

        // Advance the clock between defers so creation times differ deterministically.
        s.clock.set(1_000L);
        String h1 = s.call("search_artifacts", Map.of("deliveryPolicy", "defer")).path("resultHandle").asText();
        s.clock.set(2_000L);
        String h2 = s.call("search_artifacts", Map.of("deliveryPolicy", "defer")).path("resultHandle").asText();
        s.clock.set(3_000L);
        String h3 = s.call("search_artifacts", Map.of("deliveryPolicy", "defer")).path("resultHandle").asText();

        // h1 (oldest) was evicted by h3's store.
        JsonNode r1 = s.call("read_cached_result", Map.of("resultHandle", h1));
        assertThat(r1.path("status").asText()).isEqualTo("not_found");
        // h2 and h3 are still readable.
        assertThat(s.call("read_cached_result", Map.of("resultHandle", h2)).has("status")).isFalse();
        assertThat(s.call("read_cached_result", Map.of("resultHandle", h3)).has("status")).isFalse();
        assertThat(s.cache.size()).isEqualTo(2);
    }

    @Test
    void cacheStaysWithinEntryBoundAcrossManySeamDeferrals() throws Exception {
        MaddConfig config = new MaddConfig(32_768, 3, 1_000_000_000L, 300_000, 900_000, true);
        MaddSeamTestSupport s = new MaddSeamTestSupport(config);
        s.register("impact", 262_144, in -> big(0));
        java.util.List<String> handles = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            s.clock.set(1_000L + i * 100L);
            handles.add(s.call("impact", Map.of("deliveryPolicy", "defer")).path("resultHandle").asText());
        }
        assertThat(s.cache.size()).isEqualTo(3);
        // The 3 newest handles survive; the 3 oldest are evicted (not_found).
        long survivors = handles.stream().filter(h -> s.cache.peek(h).isPresent()).count();
        assertThat(survivors).isEqualTo(3);
        // Aggregate counter equals the exact sum of the surviving compressed entries.
        long expected = handles.stream()
                .map(h -> s.cache.peek(h).orElse(null))
                .filter(java.util.Objects::nonNull)
                .mapToLong(e -> e.compressedBytes().length)
                .sum();
        assertThat(s.cache.aggregateCompressedBytes()).isEqualTo(expected);
    }
}
