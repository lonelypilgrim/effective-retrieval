package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Sliding TTL + absolute cap + EXCLUSIVE expiry boundary (FR-015), via an injectable clock. */
class McpResultCacheTtlTest {

    private CacheEntry entryAt(McpResultCache cache, long createdAt) {
        byte[] gz = McpResultCache.gzip("{\"x\":1}".getBytes(StandardCharsets.UTF_8));
        return new CacheEntry("rh_t", "impact", "fp", "/p", "a", "g", CacheMode.PAYLOAD_NO_SOURCE,
                false, gz, 7, 65_536, List.of("x"), ResultStats.empty(), createdAt, cache.initialExpiry(createdAt));
    }

    @Test
    void expiryIsExclusiveAtBoundary() {
        AtomicLong now = new AtomicLong(0L);
        // base 1000, cap 5000 for a tight test
        MaddConfig config = new MaddConfig(32_768, 64, 1_000_000, 1_000, 5_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entryAt(cache, 0L));
        // expiry = min(0+1000, 0+5000) = 1000.
        now.set(999);
        assertThat(cache.get("rh_t")).isPresent();
        now.set(1000); // now == expiry → expired (exclusive).
        assertThat(cache.get("rh_t")).isEmpty();
    }

    @Test
    void slidingExtensionNeverExceedsAbsoluteCap() {
        AtomicLong now = new AtomicLong(0L);
        MaddConfig config = new MaddConfig(32_768, 64, 1_000_000, 1_000, 2_500, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entryAt(cache, 0L));
        // Initial expiry = min(1000, 2500) = 1000.
        now.set(900);
        // touch → min(900+1000, 0+2500) = min(1900, 2500) = 1900.
        assertThat(cache.touch("rh_t").orElseThrow().expiryMillis()).isEqualTo(1900);
        now.set(1800);
        // touch → min(1800+1000, 2500) = min(2800, 2500) = 2500 (capped).
        assertThat(cache.touch("rh_t").orElseThrow().expiryMillis()).isEqualTo(2500);
        now.set(2400);
        // touch → min(2400+1000, 2500) = 2500 (cannot exceed cap).
        assertThat(cache.touch("rh_t").orElseThrow().expiryMillis()).isEqualTo(2500);
        now.set(2500); // at the cap → expired.
        assertThat(cache.touch("rh_t")).isEmpty();
        assertThat(cache.get("rh_t")).isEmpty();
    }
}
