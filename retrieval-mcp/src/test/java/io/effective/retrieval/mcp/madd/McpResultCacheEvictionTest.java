package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Deterministic eviction order + independent entry/byte bounds + exact counter accounting (FR-014). */
class McpResultCacheEvictionTest {

    private CacheEntry entry(McpResultCache cache, String handle, long createdAt, long expiry, int payloadLen) {
        byte[] gz = McpResultCache.gzip(("{\"p\":\"" + "x".repeat(payloadLen) + "\"}").getBytes(StandardCharsets.UTF_8));
        return new CacheEntry(handle, "impact", "fp", "/p", "a", "g", CacheMode.PAYLOAD_NO_SOURCE,
                false, gz, gz.length, 65_536, List.of("p"), ResultStats.empty(), createdAt, expiry);
    }

    @Test
    void evictionOrderIsExpiredFirstThenOldestByCreationStableTieBreak() {
        // Clock stays low while seeding (so puts don't auto-drop the soon-to-expire entries), then we
        // query evictionOrder(now) directly at now=100 to assert the deterministic ordering.
        AtomicLong now = new AtomicLong(0L);
        McpResultCache cache = new McpResultCache(MaddConfig.defaults(), now::get);
        cache.put(entry(cache, "rh_live_new", 50L, 10_000L, 1));
        cache.put(entry(cache, "rh_live_old", 10L, 10_000L, 1));
        // Same expiry=90 → both expired at now=100; equal createdAt would tie-break by handle.
        cache.put(entry(cache, "rh_exp_b", 30L, 90L, 1));
        cache.put(entry(cache, "rh_exp_a", 20L, 90L, 1));

        List<String> order = cache.evictionOrder(100L);
        // expired first, oldest-by-creation; then live, oldest-by-creation.
        assertThat(order).containsExactly("rh_exp_a", "rh_exp_b", "rh_live_old", "rh_live_new");
    }

    @Test
    void evictionOrderTieBreaksByHandleWhenCreationEqual() {
        AtomicLong now = new AtomicLong(0L);
        McpResultCache cache = new McpResultCache(MaddConfig.defaults(), now::get);
        cache.put(entry(cache, "rh_c", 5L, 10_000L, 1));
        cache.put(entry(cache, "rh_a", 5L, 10_000L, 1));
        cache.put(entry(cache, "rh_b", 5L, 10_000L, 1));
        assertThat(cache.evictionOrder(0L)).containsExactly("rh_a", "rh_b", "rh_c");
    }

    @Test
    void entryCountBoundTriggersEviction() {
        AtomicLong now = new AtomicLong(0L);
        MaddConfig config = new MaddConfig(32_768, 2, 1_000_000_000L, 300_000, 900_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entry(cache, "rh_1", 1L, 500_000L, 1));
        cache.put(entry(cache, "rh_2", 2L, 500_000L, 1));
        cache.put(entry(cache, "rh_3", 3L, 500_000L, 1)); // exceeds maxEntries=2 → evict oldest (rh_1).
        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.get("rh_1")).isEmpty();
        assertThat(cache.get("rh_2")).isPresent();
        assertThat(cache.get("rh_3")).isPresent();
    }

    @Test
    void compressedByteBoundTriggersEvictionIndependently() {
        AtomicLong now = new AtomicLong(0L);
        // Big entry-count budget but a tiny byte budget.
        byte[] probe = McpResultCache.gzip(("{\"p\":\"" + "x".repeat(50) + "\"}").getBytes(StandardCharsets.UTF_8));
        long byteBudget = probe.length * 2L; // room for ~2 entries.
        MaddConfig config = new MaddConfig(32_768, 64, byteBudget, 300_000, 900_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entry(cache, "rh_1", 1L, 500_000L, 50));
        cache.put(entry(cache, "rh_2", 2L, 500_000L, 50));
        cache.put(entry(cache, "rh_3", 3L, 500_000L, 50)); // exceeds byte budget → evict oldest.
        assertThat(cache.aggregateCompressedBytes()).isLessThanOrEqualTo(byteBudget);
        assertThat(cache.get("rh_1")).isEmpty();
    }

    @Test
    void counterDecrementsExactlyPerRemoval() {
        AtomicLong now = new AtomicLong(0L);
        MaddConfig config = new MaddConfig(32_768, 1, 1_000_000_000L, 300_000, 900_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entry(cache, "rh_1", 1L, 500_000L, 1));
        long afterFirst = cache.aggregateCompressedBytes();
        cache.put(entry(cache, "rh_2", 2L, 500_000L, 1)); // evicts rh_1.
        // Only rh_2 remains; the counter equals exactly rh_2's compressed length.
        assertThat(cache.size()).isEqualTo(1);
        assertThat(cache.aggregateCompressedBytes()).isEqualTo(cache.get("rh_2").orElseThrow().compressedBytes().length);
        assertThat(afterFirst).isGreaterThan(0);
    }

    @Test
    void expiredEntriesEvictedBeforeLiveOnesOnStore() {
        AtomicLong now = new AtomicLong(0L);
        MaddConfig config = new MaddConfig(32_768, 2, 1_000_000_000L, 300_000, 900_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entry(cache, "rh_live", 1L, 500_000L, 1));
        cache.put(entry(cache, "rh_exp", 2L, 100L, 1));
        now.set(200L); // rh_exp now expired.
        cache.put(entry(cache, "rh_new", 3L, 500_000L, 1)); // should drop the expired one, keep rh_live.
        assertThat(cache.get("rh_exp")).isEmpty();
        assertThat(cache.peek("rh_live")).isPresent();
        assertThat(cache.peek("rh_new")).isPresent();
    }
}
