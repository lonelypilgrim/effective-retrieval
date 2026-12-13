package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** GZIP round-trip integrity (FR-016). */
class McpResultCacheTest {

    @Test
    void gzipRoundTripsBytesExactly() {
        byte[] input = "{\"results\":[{\"id\":\"a\"}],\"pageInfo\":{\"total\":42}}"
                .getBytes(StandardCharsets.UTF_8);
        byte[] compressed = McpResultCache.gzip(input);
        byte[] decompressed = McpResultCache.gunzip(compressed);
        assertThat(decompressed).isEqualTo(input);
    }

    @Test
    void gzipPreservesExactJsonStringNoDrift() {
        String json = "{\"a\":1,\"b\":\"héllo wörld\",\"c\":[true,false,null]}";
        byte[] input = json.getBytes(StandardCharsets.UTF_8);
        byte[] decompressed = McpResultCache.gunzip(McpResultCache.gzip(input));
        assertThat(new String(decompressed, StandardCharsets.UTF_8)).isEqualTo(json);
    }

    @Test
    void putThenGetReturnsTheStoredEntry() {
        McpResultCache cache = new McpResultCache(MaddConfig.defaults(), () -> 0L);
        byte[] gz = McpResultCache.gzip("{\"x\":1}".getBytes(StandardCharsets.UTF_8));
        CacheEntry entry = new CacheEntry("rh_1", "impact", "fp", "/p", "a", "g",
                CacheMode.PAYLOAD_NO_SOURCE, false, gz, 7, 65_536, List.of("x"), ResultStats.empty(),
                0L, 300_000L);
        cache.put(entry);
        assertThat(cache.get("rh_1")).contains(entry);
        assertThat(cache.aggregateCompressedBytes()).isEqualTo(gz.length);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void getUnknownHandleIsEmpty() {
        McpResultCache cache = new McpResultCache(MaddConfig.defaults(), () -> 0L);
        assertThat(cache.get("rh_missing")).isEmpty();
    }
}
