package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Concurrent put/read/evict: complete-or-not_found, never torn; counter reconverges (FR-014). */
class McpResultCacheConcurrencyTest {

    private CacheEntry entry(String handle, int payloadLen) {
        byte[] gz = McpResultCache.gzip(("{\"p\":\"" + "x".repeat(payloadLen) + "\"}").getBytes(StandardCharsets.UTF_8));
        return new CacheEntry(handle, "impact", "fp", "/p", "a", "g", CacheMode.PAYLOAD_NO_SOURCE,
                false, gz, gz.length, 65_536, List.of("p"), ResultStats.empty(), 0L, 10_000_000L);
    }

    @Test
    void concurrentStoreReadEvictNeverTearsAndCounterReconverges() throws Exception {
        // Bound to 32 entries so stores continuously evict under contention.
        MaddConfig config = new MaddConfig(32_768, 32, 1_000_000_000L, 10_000_000, 30_000_000, false);
        McpResultCache cache = new McpResultCache(config, () -> 0L);

        int threads = 8;
        int opsPerThread = 2_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger tornReads = new AtomicInteger();

        for (int t = 0; t < threads; t++) {
            final int seed = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < opsPerThread; i++) {
                        String handle = "rh_" + (seed * opsPerThread + i) % 100;
                        if (i % 3 == 0) {
                            cache.put(entry(handle, 10));
                        } else {
                            Optional<CacheEntry> e = cache.get(handle);
                            // A present entry MUST be complete (non-null fields), never torn.
                            if (e.isPresent()) {
                                CacheEntry ce = e.get();
                                if (ce.handle() == null || ce.compressedBytes() == null || ce.cacheMode() == null) {
                                    tornReads.incrementAndGet();
                                }
                            }
                        }
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(tornReads.get()).isZero();
        // After quiescence the aggregate counter equals the exact sum of live entries' compressed sizes.
        long expected = 0L;
        ConcurrentHashMap<String, Long> sizes = new ConcurrentHashMap<>();
        for (int h = 0; h < 100; h++) {
            cache.peek("rh_" + h).ifPresent(e -> sizes.put(e.handle(), (long) e.compressedBytes().length));
        }
        for (long s : sizes.values()) {
            expected += s;
        }
        assertThat(cache.aggregateCompressedBytes()).isEqualTo(expected);
        assertThat(cache.size()).isLessThanOrEqualTo(32);
    }
}
