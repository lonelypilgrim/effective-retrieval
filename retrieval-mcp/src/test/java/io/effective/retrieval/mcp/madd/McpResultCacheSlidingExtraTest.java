package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Additional sliding-TTL / touch / peek / initialExpiry coverage (FR-015). */
class McpResultCacheSlidingExtraTest {

    private CacheEntry entry(McpResultCache cache, String handle, long createdAt) {
        byte[] gz = McpResultCache.gzip("{\"x\":1}".getBytes(StandardCharsets.UTF_8));
        return new CacheEntry(handle, "impact", "fp", "/p", "a", "g", CacheMode.PAYLOAD_NO_SOURCE,
                false, gz, 7, 65_536, List.of("x"), ResultStats.empty(), createdAt, cache.initialExpiry(createdAt));
    }

    @Test
    void touchOfUnknownHandleIsEmpty() {
        McpResultCache cache = new McpResultCache(MaddConfig.defaults(), () -> 0L);
        assertThat(cache.touch("rh_missing")).isEmpty();
    }

    @Test
    void touchOfExpiredHandleIsEmpty() {
        AtomicLong now = new AtomicLong(0L);
        MaddConfig config = new MaddConfig(32_768, 64, 1_000_000, 1_000, 5_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entry(cache, "rh_e", 0L));
        now.set(2_000L); // past initial expiry 1000.
        assertThat(cache.touch("rh_e")).isEmpty();
    }

    @Test
    void peekReturnsEvenExpiredEntryButGetDoesNot() {
        AtomicLong now = new AtomicLong(0L);
        MaddConfig config = new MaddConfig(32_768, 64, 1_000_000, 1_000, 5_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entry(cache, "rh_p", 0L));
        now.set(2_000L);
        assertThat(cache.peek("rh_p")).isPresent(); // peek ignores expiry.
        assertThat(cache.get("rh_p")).isEmpty();     // get filters expiry.
    }

    @Test
    void initialExpiryIsMinOfBaseAndAbsoluteCap() {
        // When baseTtl > absoluteCap (degenerate), initial expiry is capped at absoluteCap.
        MaddConfig config = new MaddConfig(32_768, 64, 1_000_000, 5_000, 5_000, false);
        McpResultCache cache = new McpResultCache(config, () -> 100L);
        assertThat(cache.initialExpiry(100L)).isEqualTo(100L + 5_000L);
    }

    @Test
    void touchIsIdempotentWhenExpiryAlreadyAtCap() {
        AtomicLong now = new AtomicLong(0L);
        MaddConfig config = new MaddConfig(32_768, 64, 1_000_000, 10_000, 10_000, false);
        McpResultCache cache = new McpResultCache(config, now::get);
        cache.put(entry(cache, "rh_c", 0L)); // expiry = 10000 (== cap).
        now.set(5_000L);
        // touch → min(5000+10000, 0+10000) = 10000 == current expiry; no change, still present.
        assertThat(cache.touch("rh_c").orElseThrow().expiryMillis()).isEqualTo(10_000L);
    }
}
