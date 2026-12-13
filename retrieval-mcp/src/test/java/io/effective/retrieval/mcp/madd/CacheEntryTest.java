package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CacheEntryTest {

    private CacheEntry sample() {
        return new CacheEntry("rh_x", "search_artifacts", "fp", "/proj", "genA", "genG",
                CacheMode.PAYLOAD_NO_SOURCE, false, new byte[]{1, 2, 3}, 4242, 65_536,
                List.of("results", "pageInfo"), ResultStats.empty(), 1000L, 6000L);
    }

    @Test
    void storesAllFields() {
        CacheEntry e = sample();
        assertThat(e.handle()).isEqualTo("rh_x");
        assertThat(e.toolName()).isEqualTo("search_artifacts");
        assertThat(e.bindingKey()).isEqualTo("/proj");
        assertThat(e.artifactGenerationId()).isEqualTo("genA");
        assertThat(e.graphGenerationId()).isEqualTo("genG");
        assertThat(e.cacheMode()).isEqualTo(CacheMode.PAYLOAD_NO_SOURCE);
        assertThat(e.sourceCached()).isFalse();
        assertThat(e.uncompressedByteSize()).isEqualTo(4242);
        assertThat(e.sectionKeys()).containsExactly("results", "pageInfo");
        assertThat(e.createdAtMillis()).isEqualTo(1000L);
        assertThat(e.expiryMillis()).isEqualTo(6000L);
    }

    @Test
    void snapshotIdComposesBothGenerations() {
        assertThat(sample().snapshotId()).isEqualTo("index:genA:genG");
    }

    @Test
    void withExpiryReturnsCopyLeavingOriginalUnchanged() {
        CacheEntry original = sample();
        CacheEntry extended = original.withExpiry(9999L);
        assertThat(extended.expiryMillis()).isEqualTo(9999L);
        assertThat(original.expiryMillis()).isEqualTo(6000L);
        assertThat(extended.handle()).isEqualTo(original.handle());
        assertThat(extended.uncompressedByteSize()).isEqualTo(original.uncompressedByteSize());
        assertThat(extended.createdAtMillis()).isEqualTo(original.createdAtMillis());
    }
}
