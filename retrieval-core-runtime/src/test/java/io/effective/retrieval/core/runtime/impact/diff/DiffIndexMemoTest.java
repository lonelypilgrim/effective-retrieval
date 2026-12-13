package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 531 (T018): the span index and hashes are rebuilt only when their inputs change. */
class DiffIndexMemoTest {

    @TempDir
    Path workspace;

    @Test
    void theSameSnapshotReusesItsSpanIndexAndANewSnapshotRebuildsIt() {
        DiffIndexMemo memo = new DiffIndexMemo();
        GraphSnapshot first = DiffTestGraphs.snapshot(List.of(
                DiffTestGraphs.withEvidence("java.method:p.T#a()", "java.method", "src/p/T.java", 2, 4)), List.of());
        GraphSnapshot second = DiffTestGraphs.snapshot(List.of(
                DiffTestGraphs.withEvidence("java.method:p.T#b()", "java.method", "src/p/T.java", 6, 8)), List.of());

        ArtifactSpanIndex once = memo.spans(first);

        assertThat(memo.spans(first)).isSameAs(once);
        assertThat(memo.spans(second).forPath("src/p/T.java")).extracting(ArtifactSpanIndex.Span::artifactId)
                .containsExactly("java.method:p.T#b()");
    }

    @Test
    void hashesAreRescannedWhenTheCacheFileChangesAndAMissingCacheIsNeverHeld() throws Exception {
        DiffIndexMemo memo = new DiffIndexMemo();
        assertThat(memo.hashes(workspace)).isEmpty();
        save(Map.of("src/A.java", entry("sha256:aa")));
        Map<String, String> first = memo.hashes(workspace).orElseThrow();

        assertThat(memo.hashes(workspace).orElseThrow()).isSameAs(first);

        save(Map.of("src/A.java", entry("sha256:bb"), "src/B.java", entry("sha256:cc")));
        Files.setLastModifiedTime(FileFactCache.cachePath(workspace), FileTime.fromMillis(1_000_000L));

        assertThat(memo.hashes(workspace).orElseThrow()).containsEntry("src/A.java", "sha256:bb").hasSize(2);
    }

    private void save(Map<String, FileFactCache.FileFactEntry> entries) {
        FileFactCache.save(workspace, new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "1", List.of("java"), "h"),
                entries, Map.of(), List.of()));
    }

    private static FileFactCache.FileFactEntry entry(String hash) {
        return new FileFactCache.FileFactEntry(hash, List.of(), List.of(), List.of("java"), List.of());
    }
}
