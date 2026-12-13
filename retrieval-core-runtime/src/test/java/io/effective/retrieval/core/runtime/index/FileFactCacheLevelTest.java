package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.graph.snapshot.testutil.GzipMembers;
import io.effective.retrieval.graph.snapshot.testutil.Oracle502;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 502 (FR-004, FR-005, TQ-006): the fact cache is one gzip member written at deflate level 3. Its
 * inflated content is byte-identical to the merge base's, and a merge-base (level 6) file still loads.
 * The fixture and the captured oracle are {@link FactCacheLevel6ReferenceTest}'s.
 */
class FileFactCacheLevelTest {

    @TempDir
    Path tempDir;

    private byte[] saveFixture(Path workspace) throws Exception {
        FileFactCache.save(workspace, FactCacheLevel6ReferenceTest.fixture());
        return Files.readAllBytes(FileFactCache.cachePath(workspace));
    }

    @Test
    void inflatedContentEqualsTheMergeBaseWhileTheCompressedBytesChange() throws Exception {
        byte[] saved = saveFixture(tempDir);

        Map<String, String> oracle = Oracle502.read(getClass(), FactCacheLevel6ReferenceTest.ORACLE);
        Map<String, String> now = Oracle502.describe(saved);
        assertThat(Oracle502.content(now)).isEqualTo(Oracle502.content(oracle));
        assertThat(saved).as("not what the merge-base writer writes: the level changed")
                .isNotEqualTo(GzipMembers.mergeBaseWrite(saved));
    }

    @Test
    void theSingleMemberIsWrittenAtLevelThree() throws Exception {
        byte[] saved = saveFixture(tempDir);

        List<byte[]> members = GzipMembers.split(saved);
        assertThat(members).as("framing: one gzip stream").hasSize(1);
        assertThat(GzipMembers.writtenAtLevel(members.get(0), 3)).as("a level-3 write").isTrue();
        assertThat(GzipMembers.writtenAtLevel(members.get(0), 6)).as("not a level-6 write").isFalse();
    }

    @Test
    void aMergeBaseLevelSixCacheLoadsAndItsHeaderPeeks() throws Exception {
        byte[] saved = saveFixture(tempDir.resolve("new"));
        Path oldWorkspace = tempDir.resolve("old");
        Files.createDirectories(oldWorkspace);
        byte[] mergeBaseFile = GzipMembers.mergeBaseWrite(saved);
        Files.write(FileFactCache.cachePath(oldWorkspace), mergeBaseFile);

        assertThat(FileFactCache.peekProfileInputHash(oldWorkspace)).contains("sha256:p502");
        Optional<CacheContents> loaded = FileFactCache.load(oldWorkspace);
        assertThat(loaded).isPresent();
        assertThat(loaded.get().committedSnapshotSignature()).isEqualTo("snap-sig-502");

        Path resaved = tempDir.resolve("resaved");
        FileFactCache.save(resaved, loaded.get());
        assertThat(GzipMembers.inflate(Files.readAllBytes(FileFactCache.cachePath(resaved))))
                .as("what the new build reads from an old file is the content it was written from")
                .isEqualTo(GzipMembers.inflate(saved));
    }
}
