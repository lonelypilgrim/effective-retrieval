package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 495 (T005; US2, TQ-002, NEW-02 property 3): once a manifest has been read (and, after the memo lands,
 * memoized), ANY replacement of its bytes is seen on the very next read -- including the cases a metadata key
 * would miss: same length, same generation id, same mtime, and a crafted same-id bundle import, which the Explore
 * audit found the import path accepts. Each case reads twice first so a memo, if present, is warm.
 */
class ManifestMemoReplacementTest {

    @TempDir
    Path root;

    private final IndexingManifestStore store = new IndexingManifestStore();

    private Path manifest;

    private byte[] original;

    private String generation;

    @BeforeEach
    void indexAndWarm() throws Exception {
        original = ManifestMemoFixtures.indexed(root);
        manifest = IndexingCoordinator.manifestPath(root);
        generation = warm();
    }

    private String warm() {
        IndexingManifest first = store.load(manifest).orElseThrow();
        assertThat(store.load(manifest).orElseThrow()).isEqualTo(first);
        assertThat(store.generationId(manifest)).isEqualTo(first.generationId());
        assertThat(store.generationId(manifest)).isEqualTo(first.generationId());
        return first.generationId();
    }

    @Test
    void aSameLengthSameGenerationSameMtimeRewriteIsSeen() throws Exception {
        String before = store.load(manifest).orElseThrow().completedAt();
        FileTime mtime = Files.getLastModifiedTime(manifest);
        byte[] flipped = ManifestMemoFixtures.flipCompletedAt(original);

        Files.write(manifest, flipped);
        Files.setLastModifiedTime(manifest, mtime);

        assertThat(Files.size(manifest)).isEqualTo(original.length);
        assertThat(Files.getLastModifiedTime(manifest)).isEqualTo(mtime);
        IndexingManifest after = store.load(manifest).orElseThrow();
        assertThat(after.completedAt()).isNotEqualTo(before);
        assertThat(after).isEqualTo(ManifestReference.load(manifest).orElseThrow());
        assertThat(store.generationId(manifest)).isEqualTo(generation);
    }

    @Test
    void aCraftedSameIdBundleImportIsSeen() throws Exception {
        Path bundle = root.resolve("crafted.bundle");
        SnapshotBundleTestFixtures.export(root, bundle, "ph");
        var entries = SnapshotBundleTestFixtures.readZip(bundle);
        byte[] bundled = entries.get(SnapshotBundleTestFixtures.MANIFEST);
        assertThat(bundled).as("export copies the manifest bytes unchanged").isEqualTo(original);
        entries.put(SnapshotBundleTestFixtures.MANIFEST, ManifestMemoFixtures.flipCompletedAt(bundled));
        SnapshotBundleTestFixtures.redigest(entries);
        SnapshotBundleTestFixtures.writeZip(bundle, entries);

        var diagnostics = new SnapshotBundleStore().importInto(bundle, IndexingCoordinator.workspacePath(root), true);

        assertThat(diagnostics).as("the import path accepts a re-digested same-id bundle").extracting(Diagnostic::code)
                .isEmpty();
        byte[] live = Files.readAllBytes(manifest);
        assertThat(live).hasSameSizeAs(original).isNotEqualTo(original);
        IndexingManifest after = store.load(manifest).orElseThrow();
        assertThat(after.generationId()).isEqualTo(generation);
        assertThat(after).isEqualTo(ManifestReference.load(manifest).orElseThrow());
        assertThat(after.completedAt()).isNotEqualTo(
                ManifestMemoFixtures.JSON.readValue(original, IndexingManifest.class).completedAt());
    }

    @Test
    void aTruncatedManifestFailsOnEveryReadAndNeverReturnsTheEarlierResult() throws Exception {
        ManifestMemoFixtures.replaceAtomically(manifest, Arrays.copyOf(original, original.length / 2));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> store.load(manifest)).isInstanceOf(IndexingException.class)
                    .hasMessage("Unable to load indexing manifest " + manifest);
            assertThatThrownBy(() -> store.generationId(manifest)).isInstanceOf(IndexingException.class)
                    .hasMessage("Unable to read indexing manifest generation " + manifest);
        }
    }

    @Test
    void trailingGarbageFailsTheGenerationReadOnEveryCall() throws Exception {
        ManifestMemoFixtures.replaceAtomically(manifest,
                (new String(original, StandardCharsets.UTF_8) + "x").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> store.generationId(manifest)).isInstanceOf(IndexingException.class)
                    .hasMessageStartingWith("Unable to read indexing manifest generation " + manifest);
            // The bind tolerates trailing content (the reference does too): equal, and from the NEW bytes.
            assertThat(store.load(manifest)).isEqualTo(ManifestReference.load(manifest));
        }
    }

    @Test
    void aSchemaInvalidManifestFailsTheBindOnEveryCallWhileTheGenerationStillReads() throws Exception {
        var tree = (com.fasterxml.jackson.databind.node.ObjectNode) ManifestMemoFixtures.JSON.readTree(original);
        tree.put("unknownProperty495", true);
        ManifestMemoFixtures.replaceAtomically(manifest, ManifestMemoFixtures.bytes(tree));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> store.load(manifest)).isInstanceOf(IndexingException.class)
                    .hasMessage("Unable to load indexing manifest " + manifest);
            assertThat(store.generationId(manifest)).isEqualTo(generation);
        }
    }

    @Test
    void aDeletedManifestIsAbsentForBoth() throws Exception {
        Files.delete(manifest);
        for (int i = 0; i < 2; i++) {
            assertThat(store.load(manifest)).isEmpty();
            assertThat(store.generationId(manifest)).isNull();
        }
    }

    @Test
    void restoringTheOriginalBytesAfterAReplacementReadsTheOriginalAgain() throws Exception {
        IndexingManifest originalValue = store.load(manifest).orElseThrow();
        ManifestMemoFixtures.replaceAtomically(manifest, ManifestMemoFixtures.flipCompletedAt(original));
        assertThat(store.load(manifest).orElseThrow()).isNotEqualTo(originalValue);

        ManifestMemoFixtures.replaceAtomically(manifest, original);

        assertThat(store.load(manifest).orElseThrow()).isEqualTo(originalValue);
        assertThat(store.generationId(manifest)).isEqualTo(generation);
    }
}
