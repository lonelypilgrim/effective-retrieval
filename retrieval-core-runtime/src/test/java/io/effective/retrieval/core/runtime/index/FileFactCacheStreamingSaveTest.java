package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents;
import io.effective.retrieval.core.runtime.index.FileFactCache.CacheHeader;
import io.effective.retrieval.core.runtime.index.FileFactCache.FileFactEntry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 271: the streaming {@link FileFactCache#save} write (no whole-cache {@code byte[]}). Pins the
 * behaviors the rewrite must preserve plus the heap guard (contracts C1–C6):
 * <ul>
 *   <li>C1/T1 — production {@code save()} output is byte-identical to the buffered baseline;</li>
 *   <li>C2/T2 — {@code writeCacheTo} never emits the whole cache in one write (FR-001a heap guard);</li>
 *   <li>C3/T3 + FR-004 — round-trip via {@code load}/{@code loadStreaming}; buffered-written cache loads;</li>
 *   <li>C4 — mid-write failure leaves the prior cache intact + cleans temp; I/O → IndexingException;</li>
 *   <li>C5 — empty cache produces a valid loadable file;</li>
 *   <li>C6 — persisted key order (top-level + per-entry) is preserved (gates 173 skipChildren()).</li>
 * </ul>
 */
class FileFactCacheStreamingSaveTest {

    /** A fresh DEFAULT mapper mirrors production's {@code new ObjectMapper()} — byte-identical output. */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---- fixtures -------------------------------------------------------------------------------

    private static Evidence ev(String relpath) {
        return new Evidence("java-source", relpath, 10, 12, "snippet", "declared", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String qn, String relpath) {
        return new Artifact(id, "java.class", "root", "Foo", qn, "summary", "search text " + qn,
                relpath, Map.of("k", "v"), "java-source", "gen-1", List.of(ev(relpath)));
    }

    private static Link link(String id, String from, String to, String relpath) {
        return new Link(id, from, to, "java.calls", Confidence.EXACT, "calls", Map.of(),
                "java-source", "gen-1", List.of(ev(relpath)));
    }

    /** A rich cache exercising every persisted top-level field, incl. both 173 signatures. */
    private static CacheContents richCache() {
        CacheHeader header = new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "lucene-7",
                List.of("java-source", "tests-junit"), "sha256:cafef00d");
        Map<String, FileFactEntry> entries = new LinkedHashMap<>();
        entries.put("src/Foo.java", new FileFactEntry("sha256:deadbeef",
                List.of(artifact("java.class:com.acme.Foo", "com.acme.Foo", "src/Foo.java")),
                List.of(link("l1", "java.class:com.acme.Foo", "java.class:com.acme.Bar", "src/Foo.java")),
                List.of("java-source"), List.of("java.class:com.acme.Foo")));
        entries.put("src/Bar.java", new FileFactEntry("sha256:beadfeed",
                List.of(artifact("java.class:com.acme.Bar", "com.acme.Bar", "src/Bar.java")),
                List.of(), List.of("java-source"), List.of("java.class:com.acme.Bar")));
        Map<String, List<String>> resolutionKeys = new LinkedHashMap<>();
        resolutionKeys.put("type:com.acme.Bar", List.of("src/Foo.java"));
        Map<String, String> fingerprints = new LinkedHashMap<>();
        fingerprints.put("java.class:com.acme.Foo", "sha256:1111");
        return new CacheContents(header, entries, resolutionKeys, List.of("calls"),
                Map.of(), fingerprints, "snap-sig-abc", "cluster-sig-def");
    }

    /** An empty cache: header only, no entries. */
    private static CacheContents emptyCache() {
        return new CacheContents(new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "1",
                List.of("java-source"), "sha256:abc"), Map.of(), Map.of(), List.of());
    }

    /** A synthetically large cache whose serialized form ≫ the generator buffer (heap-guard fixture). */
    private static CacheContents largeCache(int entryCount) {
        Map<String, FileFactEntry> entries = new LinkedHashMap<>();
        for (int i = 0; i < entryCount; i++) {
            String relpath = "src/pkg/Class" + i + ".java";
            String id = "java.class:com.acme.pkg.Class" + i;
            entries.put(relpath, new FileFactEntry("sha256:hash" + i,
                    List.of(artifact(id, "com.acme.pkg.Class" + i, relpath)),
                    List.of(), List.of("java-source"), List.of(id)));
        }
        return new CacheContents(new CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION, "1",
                List.of("java-source"), "sha256:abc"), entries, Map.of(), List.of());
    }

    /**
     * The pre-271 buffered write of {@code contents}'s root, byte-for-byte as the old path produced it, at
     * the production deflate level. Feature 502 moved that level from the default (6) to
     * {@link FileFactCache#GZIP_LEVEL}. This test is about streaming versus buffering, so it follows the level.
     */
    private static byte[] bufferedBaselineBytes(CacheContents contents) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (OutputStream out = new GZIPOutputStream(baos) {
            {
                def.setLevel(FileFactCache.GZIP_LEVEL);
            }
        }) {
            out.write(MAPPER.writeValueAsBytes(FileFactCache.buildRoot(contents)));
        }
        return baos.toByteArray();
    }

    // ---- C1 / T1: byte-identity --------------------------------------------------------------

    @Test
    void streamingSaveIsByteIdenticalToBufferedWrite(@TempDir Path workspace) throws Exception {
        CacheContents contents = richCache();
        FileFactCache.save(workspace, contents);
        byte[] persisted = Files.readAllBytes(FileFactCache.cachePath(workspace));

        assertThat(persisted)
                .as("production streaming save() must produce gzip bytes identical to the buffered write")
                .isEqualTo(bufferedBaselineBytes(contents));
    }

    // ---- C2 / T2: no whole-cache buffer (FR-001a heap guard) -----------------------------------

    @Test
    void streamingWriteNeverEmitsWholeCacheInOneWrite() throws Exception {
        CacheContents large = largeCache(3000);
        int serializedLength = MAPPER.writeValueAsBytes(FileFactCache.buildRoot(large)).length;
        assertThat(serializedLength)
                .as("fixture must be large enough that one-shot vs streaming is distinguishable")
                .isGreaterThan(1_000_000);

        MaxWriteRecordingOutputStream recorder = new MaxWriteRecordingOutputStream();
        FileFactCache.writeCacheTo(recorder, large);

        assertThat(recorder.maxSingleWrite)
                .as("streaming write must never hand the sink the whole serialized cache in one write "
                        + "(buffered writeValueAsBytes would write all %d bytes at once)", serializedLength)
                .isLessThanOrEqualTo(64 * 1024);
        assertThat(recorder.totalBytes)
                .as("the full serialized form is still written, just incrementally")
                .isEqualTo(serializedLength);
    }

    // ---- C3 / T3 + FR-004: round-trip + backward compat ---------------------------------------

    @Test
    void streamingSaveRoundTripsViaLoadAndLoadStreaming(@TempDir Path workspace) {
        CacheContents contents = richCache();
        FileFactCache.save(workspace, contents);

        assertThat(FileFactCache.load(workspace)).contains(contents);

        // loadStreaming with every file forced to materialize == eager load == the original.
        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        assertThat(FileFactCache.loadStreaming(workspace, Set.of("java-source"),
                contents.entries().keySet(), seam)).contains(contents);
    }

    @Test
    void bufferedWrittenCacheLoadsUnderNewCode(@TempDir Path workspace) throws Exception {
        // FR-004: a cache produced by the pre-271 buffered writer (same on-disk format, no version bump)
        // loads identically under the new code via BOTH loaders.
        CacheContents contents = richCache();
        Files.createDirectories(workspace);
        Files.write(FileFactCache.cachePath(workspace), bufferedBaselineBytes(contents));

        assertThat(FileFactCache.load(workspace)).contains(contents);
        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        assertThat(FileFactCache.loadStreaming(workspace, Set.of("java-source"),
                contents.entries().keySet(), seam)).contains(contents);
    }

    // ---- C4: crash-safety ----------------------------------------------------------------------

    @Test
    void midWriteFailureLeavesPriorCacheIntactAndCleansTemp(@TempDir Path workspace) throws Exception {
        CacheContents committed = richCache();
        FileFactCache.save(workspace, committed); // commit A

        // Feature 357: the throwing sink is an ARGUMENT to this one call, not a process-global that
        // every other test class in this JVM would also have received while it was installed.
        CacheContents next = emptyCache(); // B — must never land
        assertThatThrownBy(() -> FileFactCache.save(workspace, next,
                out -> new AlwaysThrowingOutputStream()))
                .isInstanceOf(IndexingException.class)
                .hasRootCauseInstanceOf(IOException.class);

        // Prior cache A survives intact and is still loadable; B never landed.
        assertThat(FileFactCache.load(workspace)).contains(committed);
        // No abandoned temp sibling remains.
        try (var entries = Files.list(workspace)) {
            assertThat(entries.filter(p -> p.getFileName().toString().contains(".tmp.")).count()).isZero();
        }
    }

    @Test
    void ioFailureIsTranslatedToIndexingException(@TempDir Path workspace) throws Exception {
        // Block createDirectories: the workspace path is a regular FILE → IOException → IndexingException.
        Path asFile = workspace.resolve("not-a-dir");
        Files.createFile(asFile);
        assertThatThrownBy(() -> FileFactCache.save(asFile, emptyCache()))
                .isInstanceOf(IndexingException.class)
                .hasRootCauseInstanceOf(IOException.class);
    }

    // ---- C5: empty cache -----------------------------------------------------------------------

    @Test
    void emptyCacheSaveProducesValidLoadableFile(@TempDir Path workspace) {
        CacheContents empty = emptyCache();
        FileFactCache.save(workspace, empty);

        assertThat(FileFactCache.load(workspace)).contains(empty);
        assertThat(FileFactCache.load(workspace).orElseThrow().entries()).isEmpty();
        FileFactCache.LoadSeam seam = new FileFactCache.LoadSeam();
        assertThat(FileFactCache.loadStreaming(workspace, Set.of("java-source"), Set.of(), seam))
                .contains(empty);
    }

    // ---- C6: persisted key order (FR-003) ------------------------------------------------------

    @Test
    void persistedKeyOrderIsPreservedForStreamingSkipOptimization(@TempDir Path workspace) throws Exception {
        FileFactCache.save(workspace, richCache());
        JsonNode root;
        try (InputStream raw = Files.newInputStream(FileFactCache.cachePath(workspace));
                InputStream in = new GZIPInputStream(raw)) {
            root = MAPPER.readTree(in);
        }

        // Feature 356 (SC-008): containsExactly is the POSITIVE form of "the removed field is gone" --
        // it fails both if referrerIndex reappears and if any other key is silently dropped, which a
        // doesNotContain check would miss. The 173 ordering contract is the other half of this row.
        assertThat(fieldOrder(root)).containsExactly("header", "entries",
                "resolutionKeyIndex", "boundedLinkTypes", "unsafePluginSnapshots",
                "committedContentFingerprints", "committedSnapshotSignature",
                "clusteringProjectionSignature");

        // The per-entry layout MUST keep the skip-decision keys before materializedArtifacts (173).
        JsonNode firstEntry = root.get("entries").get("src/Foo.java");
        assertThat(fieldOrder(firstEntry)).containsExactly("contentHash", "producerPluginIds",
                "artifactIds", "rawLinks", "materializedArtifacts");
    }

    private static List<String> fieldOrder(JsonNode object) {
        List<String> names = new ArrayList<>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }

    // ---- test doubles --------------------------------------------------------------------------

    /** Records the largest single write and total bytes; never buffers, never closes anything. */
    private static final class MaxWriteRecordingOutputStream extends OutputStream {
        private int maxSingleWrite;
        private long totalBytes;

        @Override
        public void write(int b) {
            maxSingleWrite = Math.max(maxSingleWrite, 1);
            totalBytes += 1;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            maxSingleWrite = Math.max(maxSingleWrite, len);
            totalBytes += len;
        }
    }

    /** Throws on the first byte written — forces a mid-write failure for the crash-safety contract. */
    private static final class AlwaysThrowingOutputStream extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            throw new IOException("injected mid-write failure");
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            throw new IOException("injected mid-write failure");
        }
    }

    /**
     * Feature 357 (SC-005/FR-002): the injected failure is scoped to the ONE call that asks for it.
     *
     * <p><strong>What this does and does not prove.</strong> It is SEQUENTIAL, so it would also pass
     * against the old {@code static} field wrapped in a {@code try/finally} — it is not, by itself,
     * evidence that the concurrent window is closed. What closes that window is the deletion of the
     * static, which {@code TestOnlyStaticStateGuardTest} now enforces structurally. This test's job is
     * narrower and still worth having: it pins that the wrapper is per-call, so a future refactor that
     * re-hoisted it to a field would have to delete this test rather than quietly pass it.
     * Recorded because an earlier version of this comment claimed more than the test can support.
     */
    @Test
    void aWrappedSaveDoesNotAffectTheNextPlainSave(@TempDir Path workspace) throws Exception {
        assertThatThrownBy(() -> FileFactCache.save(workspace, richCache(),
                out -> new AlwaysThrowingOutputStream()))
                .isInstanceOf(IndexingException.class);

        FileFactCache.save(workspace, richCache());
        assertThat(FileFactCache.load(workspace)).contains(richCache());
    }
}
