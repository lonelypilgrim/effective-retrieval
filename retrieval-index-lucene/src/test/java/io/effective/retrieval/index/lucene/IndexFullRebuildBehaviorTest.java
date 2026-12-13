package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 270 (C4 T3/T4/T5/T8/T9/T10): behavioral guarantees of the direct-to-disk full rebuild —
 * no whole-corpus re-materialization (FR-002), crash-safety (FR-005), incremental-after-force
 * end-state (FR-008), served==load() equivalence + on-disk served directory (FR-007/FR-008),
 * mid-rebuild read isolation (FR-012), and the empty-corpus edge case.
 */
class IndexFullRebuildBehaviorTest {

    private static List<Artifact> corpusA() {
        return List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.class:com.example.RefundService", "java.class", "payments", "RefundService",
                        "com.example.RefundService", "RefundService refund payments",
                        "src/main/java/com/example/RefundService.java"));
    }

    private static List<Artifact> corpusB() {
        return List.of(
                artifact("java.class:com.example.InvoiceService", "java.class", "billing", "InvoiceService",
                        "com.example.InvoiceService", "InvoiceService invoices billing",
                        "src/main/java/com/example/InvoiceService.java"));
    }

    private static long tempSiblingCount(Path workspace) throws Exception {
        Path indexParent = workspace.resolve("lucene");
        if (!Files.isDirectory(indexParent)) {
            return 0;
        }
        try (Stream<Path> entries = Files.list(indexParent)) {
            return entries.filter(p -> p.getFileName().toString().startsWith("artifacts.tmp.")).count();
        }
    }

    // T3 (FR-002): the full-rebuild path performs NO whole-corpus storedDocuments() re-materialization,
    // and persists exactly one document per artifact (no second analysis pass, no dup/drop).
    @Test
    void fullRebuildNeverReMaterializesStoredDocumentsAndAddsEachArtifactOnce(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.indexFullRebuildToWorkspace(workspace, corpusA(), "gen-1");

        assertThat(search.storedDocumentsCallsForTest())
                .as("storedDocuments() must NOT be called on the full-rebuild path")
                .isZero();
        assertThat(search.documentCount())
                .as("exactly one persisted document per artifact (add-count == artifact-count)")
                .isEqualTo(corpusA().size());
    }

    // RED/GREEN contrast: the LEGACY save() path DOES re-materialize via storedDocuments(), so the
    // T3 assertion above is a real regression guard, not vacuously true.
    @Test
    void legacySavePathDoesReMaterializeStoredDocuments(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), "gen-1");
        search.save(workspace);
        assertThat(search.storedDocumentsCallsForTest())
                .as("legacy save() re-materializes the whole corpus")
                .isPositive();
    }

    // T4 (FR-005 / 157): a failure after the temp index is committed but before the atomic swap leaves
    // the prior persisted index intact and served, and cleans up the temp directory.
    @Test
    void failureBeforeSwapLeavesPriorIndexIntactAndCleansTemp(@TempDir Path workspace) throws Exception {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.indexFullRebuildToWorkspace(workspace, corpusA(), "gen-1");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();

        search.setFullRebuildPreSwapHookForTest(() -> {
            throw new RuntimeException("injected failure before swap");
        });
        assertThatThrownBy(() -> search.indexFullRebuildToWorkspace(workspace, corpusB(), "gen-2"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("injected failure before swap");

        // Prior index (gen-1 / corpusA) survives and is still served; the gen-2 corpus never landed.
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        assertThat(search.getById("java.class:com.example.InvoiceService")).isEmpty();
        assertThat(search.currentGenerationId()).contains("gen-1");
        // A fresh load() of the on-disk index also serves the intact prior index.
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        assertThat(reloaded.getById("java.class:com.example.OrderService")).isPresent();
        assertThat(reloaded.getById("java.class:com.example.InvoiceService")).isEmpty();
        // No abandoned temp index directory remains.
        assertThat(tempSiblingCount(workspace)).isZero();
    }

    // T9 (FR-012): at the pre-swap point the served directory STILL serves the prior committed index —
    // the in-progress temp build is never exposed to readers.
    @Test
    void midRebuildReadSeesOnlyThePriorCommittedIndex(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.indexFullRebuildToWorkspace(workspace, corpusA(), "gen-1");

        AtomicBoolean priorVisibleDuringBuild = new AtomicBoolean(false);
        AtomicBoolean newCorpusHiddenDuringBuild = new AtomicBoolean(false);
        search.setFullRebuildPreSwapHookForTest(() -> {
            // Reentrant (same thread holds the monitor): the served directory is still the prior one.
            priorVisibleDuringBuild.set(search.getById("java.class:com.example.OrderService").isPresent());
            newCorpusHiddenDuringBuild.set(search.getById("java.class:com.example.InvoiceService").isEmpty());
            assertThat(search.servedDirectoryIsFileSystemBackedForTest()).isTrue();
        });

        search.indexFullRebuildToWorkspace(workspace, corpusB(), "gen-2");

        assertThat(priorVisibleDuringBuild).as("prior corpus visible pre-swap").isTrue();
        assertThat(newCorpusHiddenDuringBuild).as("new temp build hidden pre-swap").isTrue();
        // After completion the swap+repoint took effect: the new corpus is served, the old is gone.
        assertThat(search.getById("java.class:com.example.InvoiceService")).isPresent();
        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(search.currentGenerationId()).contains("gen-2");
    }

    // T8 (FR-007/FR-008): post-rebuild in-session reads equal a fresh load() of the same directory,
    // and the served directory is the on-disk FSDirectory (== applyIncremental's end-state).
    @Test
    void postRebuildInSessionReadsEqualFreshLoadAndServeFromDisk(@TempDir Path workspace) {
        LuceneArtifactSearch inSession = new LuceneArtifactSearch();
        inSession.indexFullRebuildToWorkspace(workspace, corpusA(), "gen-1");

        assertThat(inSession.servedDirectoryIsFileSystemBackedForTest())
                .as("served directory must be the on-disk FSDirectory, not the in-memory ByteBuffersDirectory")
                .isTrue();

        LuceneArtifactSearch fresh = new LuceneArtifactSearch();
        fresh.load(workspace);
        for (String q : List.of("OrderService listAll", "RefundService refund")) {
            assertThat(inSession.searchCandidates(q, null, null, DEFAULT_CONTROLS)
                    .stream().map(r -> r.artifactId()).toList())
                    .as("in-session vs fresh-load results for '%s'", q)
                    .containsExactlyElementsOf(fresh.searchCandidates(q, null, null, DEFAULT_CONTROLS)
                            .stream().map(r -> r.artifactId()).toList());
        }
        assertThat(inSession.currentGenerationId()).isEqualTo(fresh.currentGenerationId());
    }

    // T5 (FR-008): a subsequent incremental run starts cleanly from the post-force on-disk served
    // state (no live writer held on the served dir, correct object shape) and its commit is served.
    @Test
    void incrementalAfterForceRebuildAppliesFromTheOnDiskEndState(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.indexFullRebuildToWorkspace(workspace, corpusA(), "gen-1");

        Artifact added = artifact("java.class:com.example.InvoiceService", "java.class", "billing",
                "InvoiceService", "com.example.InvoiceService", "InvoiceService invoices billing",
                "src/main/java/com/example/InvoiceService.java");
        java.util.Set<String> written = search.applyIncremental(workspace,
                List.of("java.class:com.example.RefundService"), List.of(added), "gen-2");

        assertThat(written).containsExactly("java.class:com.example.InvoiceService");
        assertThat(search.getById("java.class:com.example.InvoiceService")).isPresent();
        assertThat(search.getById("java.class:com.example.RefundService")).isEmpty();
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        assertThat(search.currentGenerationId()).contains("gen-2");
    }

    // T4 (FR-005 / C2 error contract): a real IOException raised inside the build (here: the index
    // directory's parent already exists as a regular FILE, so createDirectories throws) is translated
    // to LuceneArtifactSearchException — the same mapping save() uses — and nothing is left behind.
    @Test
    void ioExceptionDuringBuildIsTranslatedToLuceneArtifactSearchException(@TempDir Path workspace)
            throws Exception {
        // <workspace>/lucene is where the index dir's parent must be created; block it with a file.
        Files.createFile(workspace.resolve("lucene"));
        LuceneArtifactSearch search = new LuceneArtifactSearch();

        assertThatThrownBy(() -> search.indexFullRebuildToWorkspace(workspace, corpusA(), "gen-1"))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasRootCauseInstanceOf(java.io.IOException.class);
        assertThat(tempSiblingCount(workspace)).isZero();
    }

    // T10: an empty-corpus full rebuild produces a valid empty persisted index + commit/generation.
    @Test
    void emptyCorpusFullRebuildProducesValidEmptyPersistedIndex(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.indexFullRebuildToWorkspace(workspace, List.of(), "gen-empty");

        assertThat(search.documentCount()).isZero();
        assertThat(search.currentGenerationId()).contains("gen-empty");
        assertThat(search.searchCandidates("anything", null, null, DEFAULT_CONTROLS)).isEmpty();
        // The persisted empty index loads cleanly as an empty index.
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        assertThat(reloaded.documentCount()).isZero();
        assertThat(reloaded.currentGenerationId()).contains("gen-empty");
    }
}
