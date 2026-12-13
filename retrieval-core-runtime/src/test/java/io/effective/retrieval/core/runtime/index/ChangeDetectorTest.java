package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T008): change classification off the cache key-set vs one project walk; rename =
 * delete+add; the changed-file selector accepts exactly added∪modified. Exact set assertions.
 */
class ChangeDetectorTest {

    private FileFactCache.FileFactEntry entry(String contentHash) {
        return new FileFactCache.FileFactEntry(contentHash, List.of(), List.of(), List.of(), List.of());
    }

    private Map<String, FileFactCache.FileFactEntry> cacheOf(Path root, String... relpaths) throws Exception {
        Map<String, FileFactCache.FileFactEntry> cache = new LinkedHashMap<>();
        for (String rel : relpaths) {
            Path file = root.resolve(rel);
            String hash = Files.exists(file)
                    ? FileFactCache.contentHash(Files.readAllBytes(file))
                    : "sha256:absent";
            cache.put(rel, entry(hash));
        }
        return cache;
    }

    private void write(Path root, String rel, String content) throws Exception {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void classifiesAddedModifiedDeletedUnchanged(@TempDir Path root) throws Exception {
        write(root, "a.txt", "alpha");
        write(root, "b.txt", "beta");
        write(root, "c.txt", "gamma");
        // Cache knows a (same), b (different content), d (deleted — not on disk). c is new (added).
        Map<String, FileFactCache.FileFactEntry> cache = new LinkedHashMap<>();
        cache.put("a.txt", entry(FileFactCache.contentHash(Files.readAllBytes(root.resolve("a.txt")))));
        cache.put("b.txt", entry("sha256:stale"));
        cache.put("d.txt", entry("sha256:whatever"));

        ChangeDetector.ChangeSet cs = ChangeDetector.detect(root, FileSelector.acceptAll(),
                p -> false, cache);

        assertThat(cs.added()).containsExactly("c.txt");
        assertThat(cs.modified()).containsExactly("b.txt");
        assertThat(cs.deleted()).containsExactly("d.txt");
        assertThat(cs.unchanged()).containsExactly("a.txt");
    }

    @Test
    void renameIsDeletePlusAdd(@TempDir Path root) throws Exception {
        write(root, "new/Name.txt", "same content");
        Map<String, FileFactCache.FileFactEntry> cache = cacheOf(root); // empty after, populate old path
        cache.put("old/Name.txt", entry(FileFactCache.contentHash("same content".getBytes())));

        ChangeDetector.ChangeSet cs = ChangeDetector.detect(root, FileSelector.acceptAll(), p -> false, cache);

        assertThat(cs.added()).containsExactly("new/Name.txt");
        assertThat(cs.deleted()).containsExactly("old/Name.txt");
        assertThat(cs.modified()).isEmpty();
        assertThat(cs.unchanged()).isEmpty();
    }

    @Test
    void changedFileSelectorAcceptsExactlyAddedUnionModified(@TempDir Path root) throws Exception {
        write(root, "added.txt", "x");
        write(root, "modified.txt", "y");
        write(root, "unchanged.txt", "z");
        Map<String, FileFactCache.FileFactEntry> cache = new LinkedHashMap<>();
        cache.put("modified.txt", entry("sha256:stale"));
        cache.put("unchanged.txt", entry(FileFactCache.contentHash("z".getBytes())));

        ChangeDetector.ChangeSet cs = ChangeDetector.detect(root, FileSelector.acceptAll(), p -> false, cache);
        assertThat(cs.changedFiles()).containsExactlyInAnyOrder("added.txt", "modified.txt");

        FileSelector selector = ChangeDetector.changedFileSelector(cs.changedFiles());
        assertThat(selector.accepts("added.txt")).isTrue();
        assertThat(selector.accepts("modified.txt")).isTrue();
        assertThat(selector.accepts("unchanged.txt")).isFalse();
        assertThat(selector.accepts("other.txt")).isFalse();
        assertThat(selector.accepts(null)).isFalse();
    }

    @Test
    void noOpWhenNothingChanged(@TempDir Path root) throws Exception {
        write(root, "a.txt", "alpha");
        Map<String, FileFactCache.FileFactEntry> cache = new LinkedHashMap<>();
        cache.put("a.txt", entry(FileFactCache.contentHash("alpha".getBytes())));

        ChangeDetector.ChangeSet cs = ChangeDetector.detect(root, FileSelector.acceptAll(), p -> false, cache);
        assertThat(cs.isNoOp()).isTrue();
        assertThat(cs.isSingleFileModify()).isFalse();
    }

    @Test
    void singleFileModifyDetectedDistinctlyFromMultiOrAdd(@TempDir Path root) throws Exception {
        write(root, "a.txt", "alpha-new");
        write(root, "b.txt", "beta");
        Map<String, FileFactCache.FileFactEntry> cache = new LinkedHashMap<>();
        cache.put("a.txt", entry("sha256:stale"));
        cache.put("b.txt", entry(FileFactCache.contentHash("beta".getBytes())));

        ChangeDetector.ChangeSet cs = ChangeDetector.detect(root, FileSelector.acceptAll(), p -> false, cache);
        assertThat(cs.isSingleFileModify()).isTrue();
    }

    @Test
    void secretSkipAndSelectorExcludeFilesFromTheScan(@TempDir Path root) throws Exception {
        write(root, "keep.txt", "k");
        write(root, "secret.env", "s");
        write(root, "skip/ignored.txt", "i");
        Map<String, FileFactCache.FileFactEntry> cache = Map.of();

        // secretSkip rejects *.env; the selector excludes the skip/ dir.
        FileSelector selector = FileSelector.of(List.of(), List.of("skip/**"));
        ChangeDetector.ChangeSet cs = ChangeDetector.detect(root, selector,
                rel -> rel.endsWith(".env"), cache);

        assertThat(cs.added()).containsExactly("keep.txt");
    }
}
