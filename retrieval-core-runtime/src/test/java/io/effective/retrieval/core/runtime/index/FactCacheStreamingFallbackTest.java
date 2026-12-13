package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheHeader;
import io.effective.retrieval.core.runtime.index.FileFactCache.FileFactEntry;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (lever b, FR-B5): the streaming token loader falls back to the eager load on ANY
 * ambiguity (corrupt / unexpected-shape cache, missing header), never returning a partial/incorrect
 * union; and on a missing cache it returns empty (full-rebuild fallback).
 */
class FactCacheStreamingFallbackTest {

    @TempDir
    Path tempDir;

    private static Artifact artifact(String id, String producer) {
        String kind = id.substring(0, id.indexOf(':'));
        return new Artifact(id, kind, "root", "n", "n", "summary", "txt", "src/X.java", Map.of(),
                producer, "gen-1", List.of(new Evidence(producer, "src/X.java", 1, 2, "s", "r",
                        Confidence.EXACT)));
    }

    @Test
    void corruptGzipFallsBackWithoutCrashing() throws Exception {
        // Write garbage at the cache path → both load and loadStreaming must degrade to empty, not throw.
        Path cache = FileFactCache.cachePath(tempDir);
        Files.createDirectories(tempDir);
        Files.write(cache, new byte[] {0x1f, (byte) 0x8b, 0x00, 0x01, 0x02, 0x03});
        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        assertThat(FileFactCache.loadStreaming(tempDir, Set.of("java"), Set.of(), seam))
                .as("corrupt cache → conservative empty (full rebuild), never a crash").isEmpty();
    }

    @Test
    void nonObjectRootFallsBackToEagerLoad() throws Exception {
        // A valid gzip whose JSON root is an ARRAY, not the expected object → eager fallback → empty.
        Path cache = FileFactCache.cachePath(tempDir);
        Files.createDirectories(tempDir);
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(cache))) {
            out.write("[1,2,3]".getBytes());
        }
        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        assertThat(FileFactCache.loadStreaming(tempDir, Set.of("java"), Set.of(), seam)).isEmpty();
    }

    @Test
    void wellFormedCacheStreamsAndPreservesAllConsumedStructures() {
        CacheHeader header = new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "lucene-v1",
                List.of("java"), "ph");
        FileFactEntry e = new FileFactEntry("sha256:h", List.of(artifact("java.class:A", "java")),
                List.of(), List.of("java"), List.of("java.class:A"));
        FileFactCache.save(tempDir, new CacheContents(header, Map.of("src/A.java", e), Map.of(),
                List.of("calls"), Map.of(), Map.of("java.class:A", "fp"), "snap-sig", "proj-sig"));

        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        Optional<CacheContents> loaded = FileFactCache.loadStreaming(tempDir, Set.of("java"), Set.of(), seam);
        assertThat(loaded).isPresent();
        CacheContents c = loaded.get();
        assertThat(seam.streamingLoadUsed).isTrue();
        assertThat(c.committedSnapshotSignature()).isEqualTo("snap-sig");
        assertThat(c.clusteringProjectionSignature()).isEqualTo("proj-sig");
        assertThat(c.committedContentFingerprints()).containsEntry("java.class:A", "fp");
        assertThat(c.boundedLinkTypes()).containsExactly("calls");
        assertThat(c.entries().get("src/A.java").materializedArtifacts()).hasSize(1);
    }
}
