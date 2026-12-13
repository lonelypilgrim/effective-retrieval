package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 531 (T010, plan R5): indexed fingerprints come from the fact cache, or not at all. */
class IndexedFileHashesTest {

    @TempDir
    Path workspace;

    @Test
    void theFactCacheGivesEachIndexedPathItsContentHash() {
        FileFactCache.save(workspace, new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "1", List.of("java"), "h"),
                Map.of("src/A.java", entry("sha256:aa"), "src/B.java", entry("sha256:bb")), Map.of(), List.of()));

        assertThat(IndexedFileHashes.scan(workspace)).contains(Map.of("src/A.java", "sha256:aa",
                "src/B.java", "sha256:bb"));
    }

    @Test
    void theOwningGenerationIsReadFromTheSameFileAsTheHashes() {
        FileFactCache.save(workspace, new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "1", List.of("java"), "h",
                        "generation-7"),
                Map.of("src/A.java", entry("sha256:aa")), Map.of(), List.of()));

        assertThat(IndexedFileHashes.scanWithOwner(workspace)).contains(
                new IndexedFileHashes.Indexed("generation-7", Map.of("src/A.java", "sha256:aa")));
    }

    @Test
    void aHeaderNamingNoGenerationHasANullOwner() {
        FileFactCache.save(workspace, new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "1", List.of("java"), "h"),
                Map.of("src/A.java", entry("sha256:aa")), Map.of(), List.of()));

        assertThat(IndexedFileHashes.scanWithOwner(workspace)).contains(
                new IndexedFileHashes.Indexed(null, Map.of("src/A.java", "sha256:aa")));
    }

    @Test
    void aMissingCacheGivesNoFingerprints() {
        assertThat(IndexedFileHashes.scan(workspace)).isEmpty();
    }

    @Test
    void anUnreadableCacheGivesNoFingerprints() throws Exception {
        Files.writeString(FileFactCache.cachePath(workspace), "not gzip");

        assertThat(IndexedFileHashes.scan(workspace)).isEmpty();
    }

    private static FileFactCache.FileFactEntry entry(String hash) {
        return new FileFactCache.FileFactEntry(hash, List.of(), List.of(), List.of("java"), List.of());
    }
}
