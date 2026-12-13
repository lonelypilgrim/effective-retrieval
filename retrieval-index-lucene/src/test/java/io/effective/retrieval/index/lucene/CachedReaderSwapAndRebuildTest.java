package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 196 (T008 + T009) — FR-002 trigger (b) {@code load()}/{@code replaceDirectory} swap
 * (close ordering, load-failure mid-swap, close-failure of a superseded reader) and trigger (d)
 * the FULL-rebuild {@code index()}+{@code save()}/{@code atomicSwapDirectory} seam over a
 * previously-loaded FSDirectory — which also empirically asserts the plan-critique I-3
 * load-bearing mechanism ({@code FSDirectory.listAll()} re-resolves the stored {@code Path} per
 * call, so the live in-JVM directory observes the post-swap segments file).
 */
class CachedReaderSwapAndRebuildTest {

    private static List<Artifact> corpusA() {
        return List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"));
    }

    private static List<Artifact> corpusB() {
        return List.of(
                artifact("java.class:com.example.InvoiceService", "java.class", "billing", "InvoiceService",
                        "com.example.InvoiceService", "InvoiceService invoices billing",
                        "src/main/java/com/example/InvoiceService.java"));
    }

    @Test
    void loadSwapServesNewCorpusAndClosesSupersededReaderExactlyOnce(@TempDir Path workspaceB) {
        LuceneArtifactSearch builder = new LuceneArtifactSearch();
        builder.index(corpusB(), "gen-b");
        builder.save(workspaceB);

        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), "gen-a");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader before = search.peekCachedReader();
        assertThat(before).isNotNull();

        search.load(workspaceB); // trigger (b): replaceDirectory D1 -> D2

        // No corpus-A result survives; D2 bytes serve; no AlreadyClosedException escapes.
        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(search.getById("java.class:com.example.InvoiceService")).isPresent();
        assertThat(search.currentGenerationId()).contains("gen-b");
        // The superseded reader was closed BEFORE/with D1's close — exactly once (refCount==0).
        assertThat(before.getRefCount()).isZero();
    }

    @Test
    void loadFailureMidSwapKeepsServingTheOldCoherentGeneration(@TempDir Path corruptWorkspace)
            throws Exception {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), "gen-a");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader before = search.peekCachedReader();

        Path indexDir = corruptWorkspace.resolve("lucene").resolve("artifacts");
        Files.createDirectories(indexDir);
        Files.write(indexDir.resolve("segments_1"), new byte[] {1, 2, 3, 4}); // garbage commit

        assertThatThrownBy(() -> search.load(corruptWorkspace))
                .isInstanceOf(LuceneArtifactSearchException.class);

        // The cached reader/serving state stays on the OLD coherent generation.
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        assertThat(search.currentGenerationId()).contains("gen-a");
        assertThat(search.peekCachedReader()).isSameAs(before);
        assertThat(before.getRefCount()).isEqualTo(1);
    }

    @Test
    void closeFailureOfSupersededReaderDoesNotCorruptServingFromTheReplacement() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        FailureInjectingDirectory failing = new FailureInjectingDirectory(new ByteBuffersDirectory());
        search.replaceDirectoryForTest(failing);
        search.index(corpusA(), "gen-a");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader before = search.peekCachedReader();

        // Build the replacement OUTSIDE the failing directory, then swap: only the superseded
        // reader's close touches the armed wrapper.
        LuceneArtifactSearch builder = new LuceneArtifactSearch();
        builder.index(corpusB(), "gen-b");
        failing.throwOnInputClose = true; // the superseded reader's close will throw (FR-003)
        search.replaceDirectoryForTest(builder.currentDirectory());
        failing.throwOnInputClose = false;

        assertThat(before.getRefCount()).isZero();
        assertThat(search.getById("java.class:com.example.InvoiceService")).isPresent();
        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(search.currentGenerationId()).contains("gen-b");
    }

    @Test
    void fullRebuildSaveSeamServesTheNewOnDiskGeneration(@TempDir Path workspace) {
        // Build a persisted workspace and load it (live FSDirectory serving).
        LuceneArtifactSearch builder = new LuceneArtifactSearch();
        builder.index(corpusA(), "gen-a");
        builder.save(workspace);
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(workspace);
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader before = search.peekCachedReader();
        assertThat(before).isNotNull();

        // The IndexingCoordinator FULL-rebuild sequence: index() in-place commit THEN
        // save(workspace)/atomicSwapDirectory — NO replaceDirectory call (FR-002(d)).
        search.index(corpusB(), "gen-b");
        search.save(workspace);

        // The very next read serves the new ON-DISK generation's bytes; the known-only-pre-rebuild
        // artifact is absent (SC-005); no unlinked-FD stale serving.
        assertThat(search.currentGenerationId()).contains("gen-b");
        assertThat(search.getById("java.class:com.example.InvoiceService")).isPresent();
        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(before.getRefCount()).isZero();

        // Plan R4: save() itself serialized the POST-commit docs — a fresh second instance loading
        // the workspace sees gen-b content (also proves the I-3 listAll re-resolution end-to-end).
        LuceneArtifactSearch verifier = new LuceneArtifactSearch();
        verifier.load(workspace);
        assertThat(verifier.currentGenerationId()).contains("gen-b");
        assertThat(verifier.getById("java.class:com.example.InvoiceService")).isPresent();
        assertThat(verifier.getById("java.class:com.example.OrderService")).isEmpty();
    }
}
