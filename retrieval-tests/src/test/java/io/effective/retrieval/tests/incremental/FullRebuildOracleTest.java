package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T021/FR-014/SC-001): the full-rebuild ORACLE — the non-negotiable correctness gate.
 *
 * <p>For each edit-class (a)-(l): index a base tree (run 1, establishes the cache), apply the edit,
 * RE-INDEX (run 2 — the coordinator auto-selects the incremental fast path when eligible), then index
 * a FRESH COPY of the same edited tree in a separate workspace (a from-scratch FULL rebuild, no
 * cache), and assert the two results are EQUAL on all 5 oracle dimensions (id set; canonical survivor
 * incl. sourceLocation/dupCount/name/qn/kind/module/fields; sorted merged evidence; post-dangling-drop
 * snapshot links incl. confidence/reason/evidence; merged-link fields) — excluding generationId.
 *
 * <p>CRITICAL (test-critique fix): every case ALSO asserts WHICH path run 2 took
 * ({@link RunType#INCREMENTAL_REINDEX} for the single-file-modify cases that must exercise the
 * incremental mechanism, {@link RunType#INCREMENTAL_FALLBACK} for the inherently-multi-file edits
 * (add/delete/rename/move) that cannot be single-file modifies in v1). A "passing" oracle comparison
 * is meaningless if run 2 was secretly a full rebuild, so the path is part of the assertion.
 *
 * <p>The single-file-modify cases — (a) body, (e)/(l) resolution flip, (f) produce+link, (g') sole-
 * producer id-churn, (i) duplicate-occurrence reorder, (i') in-file id churn, (a2) line shift — drive
 * eviction + dedup + re-link-all + snapshot correctness ON the incremental path.
 */
class FullRebuildOracleTest {

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /**
     * Indexes the tree at A (run 1), runs {@code edit}, re-indexes A asserting it took {@code expected},
     * then full-indexes a copy at B and asserts oracle-equality on all 5 dimensions.
     */
    private void assertReindexEqualsFullRebuild(Path workA, Path workB, RunType expected, Edit edit)
            throws IOException {
        Path projA = workA.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        IncrementalOracleHarness.index(projA, IncrementalOracleHarness.nodePlugins()); // run 1: full + cache

        edit.apply(projA); // mutate the tree

        IndexingManifest reindex = IncrementalOracleHarness.index(projA,
                IncrementalOracleHarness.nodePlugins()); // run 2: incremental when eligible
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("run 2 must take the %s path (else the oracle compares full-vs-full and proves nothing)",
                        expected)
                .isEqualTo(expected);
        IncrementalOracleHarness.IndexCapture reindexCapture = IncrementalOracleHarness.capture(projA);

        // Fresh FULL rebuild of the SAME edited tree in a separate workspace (no cache).
        Path projB = workB.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, IncrementalOracleHarness.nodePlugins());
        IncrementalOracleHarness.IndexCapture fullCapture = IncrementalOracleHarness.capture(projB);

        assertThat(reindexCapture.artifactsById())
                .as("dimension 1-3 (artifact id set + canonical survivor + sorted evidence)")
                .isEqualTo(fullCapture.artifactsById());
        assertThat(reindexCapture.linksByKey())
                .as("dimension 4-5 (snapshot links + merged link fields, incl. confidence/reason)")
                .isEqualTo(fullCapture.linksByKey());
        // The manifest is FRESH (a real generationId) on both paths.
        assertThat(reindex.generationId()).isNotBlank();
    }

    /**
     * Base tree: node files with intra- and cross-file references and a duplicate-id occurrence.
     * <pre>
     *   a.node:  A1 (->B1), A2 (->Z1 dangling at base — the resolution-flip hook)
     *   b.node:  B1 (->C1), B2
     *   c.node:  C1, DUP (sourceLocation c.node)
     *   d.node:  DUP (sourceLocation d.node) — duplicate id; canonical survivor = min sourceLocation
     *   e.node:  E1 (->C1), E2 (->C1) — a SECOND unchanged referrer of C1 (the (g') two-referrer hook)
     * </pre>
     */
    private void seedBaseTree(Path proj) throws IOException {
        write(proj, "a.node", "A1|Alpha1|B1\nA2|Alpha2|Z1\n");
        write(proj, "b.node", "B1|Bravo1|C1\nB2|Bravo2|\n");
        write(proj, "c.node", "C1|Charlie1|\nDUP|DupName|\n");
        write(proj, "d.node", "DUP|DupName|\n");
        write(proj, "e.node", "E1|Echo1|C1\nE2|Echo2|C1\n");
    }

    @Test
    void editA_modifyBody(@TempDir Path a, @TempDir Path b) throws IOException {
        // Modify a node's name (body) within an existing file — the v1 incremental fast path.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n"));
    }

    @Test
    void editB_addFile_assertsFallback(@TempDir Path a, @TempDir Path b) throws IOException {
        // (b) ADD is inherently multi-file in v1 → assert it FALLS BACK and the fallback is oracle-equal
        // (still a useful dedup/determinism check of the full-rebuild path).
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_FALLBACK, proj ->
                write(proj, "added.node", "NEW1|New1|A1\n"));
    }

    @Test
    void editC_deleteFile_assertsFallback(@TempDir Path a, @TempDir Path b) throws IOException {
        // (c) DELETE is inherently multi-file in v1 → assert fallback + oracle-equal.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_FALLBACK, proj ->
                Files.delete(proj.resolve("d.node")));
    }

    @Test
    void editD_renameFile_assertsFallback(@TempDir Path a, @TempDir Path b) throws IOException {
        // (d) RENAME = delete+add → assert fallback + oracle-equal.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_FALLBACK, proj -> {
            String content = Files.readString(proj.resolve("d.node"));
            Files.delete(proj.resolve("d.node"));
            write(proj, "renamed/d.node", content);
        });
    }

    @Test
    void editE_crossFileLinkResolvedByEditToAnotherFile(@TempDir Path a, @TempDir Path b) throws IOException {
        // (e) A2 references Z1 (dangling at base). MODIFY c.node to add Z1 so A2's cross-file link now
        // resolves — an edit to c.node flips the resolution of a link emitted from the UNCHANGED a.node.
        // Single-file modify → INCREMENTAL.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "c.node", "C1|Charlie1|\nDUP|DupName|\nZ1|Zulu1|\n"));
    }

    @Test
    void editF_aProducesAndLinksB(@TempDir Path a, @TempDir Path b) throws IOException {
        // (f) One modified file both PRODUCES a node and LINKS to another node in the same file.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "b.node", "B1|Bravo1|C1\nB2|Bravo2|B1\nB3|Bravo3|B2\n"));
    }

    @Test
    void editG_deleteFileWithInboundLinks_assertsFallback(@TempDir Path a, @TempDir Path b) throws IOException {
        // (g) DELETE c.node (sole producer of C1) — b.node + e.node references to C1 dangle. Inherently
        // multi-file in v1 → assert fallback + oracle-equal.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_FALLBACK, proj ->
                Files.delete(proj.resolve("c.node")));
    }

    @Test
    void editGPrime_soleProducerIdChurnDropsAnIdTwoUnchangedFilesLinkTo(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // (g') reconstructed as a SINGLE-FILE MODIFY: c.node is the SOLE producer of C1, and TWO UNCHANGED
        // files (b.node, e.node) link to C1. MODIFY c.node to DROP the C1 id (in-file eviction) while
        // keeping the file present. The incremental path must EVICT C1 from Lucene and the snapshot must
        // DROP all three now-dangling inbound links — oracle-equal to a full rebuild. INCREMENTAL.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "c.node", "C2|Charlie2|\nDUP|DupName|\n"));
    }

    @Test
    void editI_duplicateOccurrenceReorderViaSingleFileModify(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // (i) reconstructed as a SINGLE-FILE MODIFY: DUP is produced by BOTH c.node and d.node. MODIFY
        // c.node so DUP's occurrence ORDER through the cache changes (DUP moves to the FIRST line of
        // c.node), without adding/removing a file. Order-independent dedup must still pick the canonical
        // survivor (min sourceLocation) identically to a full rebuild. INCREMENTAL.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "c.node", "DUP|DupName|\nC1|Charlie1|\n"));
    }

    @Test
    void editIPrime_addAndRemoveIdsInOneFile(@TempDir Path a, @TempDir Path b) throws IOException {
        // (i') b.node now produces B1 + B3 (B2 removed) — id churn within one modified file: B2 is evicted,
        // B3 is added, all via the incremental path. INCREMENTAL.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "b.node", "B1|Bravo1|C1\nB3|Bravo3|\n"));
    }

    @Test
    void editK_movedFile_assertsFallback(@TempDir Path a, @TempDir Path b) throws IOException {
        // (k) MOVE b.node into a subdir (ids are content-derived, so they are unchanged but the
        // sourceLocation changes) — delete+add. Inherently multi-file → assert fallback + oracle-equal.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_FALLBACK, proj -> {
            String content = Files.readString(proj.resolve("b.node"));
            Files.delete(proj.resolve("b.node"));
            write(proj, "sub/b.node", content);
        });
    }

    @Test
    void editL_siblingInductionResolutionFlipViaSingleFileModify(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // (l) THE resolution-flip falsifier, as a SINGLE-FILE MODIFY: a.node (UNCHANGED) emits A2->Z1,
        // dangling at base because no file produces Z1. MODIFY c.node to INTRODUCE a sibling producer of
        // Z1. The link from the UNCHANGED a.node must flip from dropped (dangling) to kept (resolved) on
        // the INCREMENTAL path, because re-link-all re-resolves every link against the COMPLETE post-edit
        // artifact set — assert oracle-equal on the resolution-state dimension (confidence/reason/fields).
        // INCREMENTAL. (This is the case proving re-link-all on the fast path handles a resolution flip.)
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "c.node", "C1|Charlie1|\nDUP|DupName|\nZ1|Zulu1|\n"));
    }

    @Test
    void editL2_resolutionFlipToStillPresentTargetChangesCandidateSet(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // A distinct incremental resolution-flip: MODIFY b.node so it ALSO emits a link B2->Z1 to a target
        // that is STILL ABSENT, AND introduce Z1 in the SAME modified file so the UNCHANGED a.node's A2->Z1
        // link flips to resolved — the candidate (present-id) set changes via a single-file modify. The
        // unchanged file's link resolution must match the full rebuild. INCREMENTAL.
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "b.node", "B1|Bravo1|C1\nB2|Bravo2|Z1\nZ1|Zulu1|\n"));
    }

    @Test
    void editA2_modifyShiftsEvidenceLineNumbers(@TempDir Path a, @TempDir Path b) throws IOException {
        // Insert a leading node line in b.node so B1/B2 shift down — the canonical survivor's
        // evidence lineStart/lineEnd must match a full rebuild (oracle dimension 2/3 catch a stale line).
        assertReindexEqualsFullRebuild(a, b, RunType.INCREMENTAL_REINDEX, proj ->
                write(proj, "b.node", "B0|Bravo0|\nB1|Bravo1|C1\nB2|Bravo2|\n"));
    }

    @Test
    void twoConsecutiveIncrementalModifiesEachStayOracleEqual(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        IncrementalOracleHarness.index(projA, IncrementalOracleHarness.nodePlugins()); // run 1: full

        // First incremental modify.
        write(projA, "b.node", "B1|Bravo1FIRST|C1\nB2|Bravo2|\n");
        IndexingManifest first = IncrementalOracleHarness.index(projA, IncrementalOracleHarness.nodePlugins());
        assertThat(IncrementalOracleHarness.runType(first)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        // Second incremental modify (chains off the incremental-written cache).
        write(projA, "b.node", "B1|Bravo1SECOND|C1\nB2|Bravo2|\n");
        IndexingManifest second = IncrementalOracleHarness.index(projA, IncrementalOracleHarness.nodePlugins());
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        IncrementalOracleHarness.IndexCapture incremental = IncrementalOracleHarness.capture(projA);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, IncrementalOracleHarness.nodePlugins());
        IncrementalOracleHarness.IndexCapture full = IncrementalOracleHarness.capture(projB);

        assertThat(incremental.artifactsById()).isEqualTo(full.artifactsById());
        assertThat(incremental.linksByKey()).isEqualTo(full.linksByKey());
    }

    @Test
    void singleFileModifyTakesIncrementalFastPath(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seedBaseTree(proj);
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        write(proj, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest manifest = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        // The single-file MODIFY engaged the incremental path (not a fallback).
        assertThat(manifest.diagnostics()).anyMatch(d ->
                d.code().equals(IndexDiagnosticCodes.INCREMENTAL_REINDEX));
        assertThat(manifest.diagnostics()).noneMatch(d ->
                d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK));
    }

    @FunctionalInterface
    private interface Edit {
        void apply(Path projectRoot) throws IOException;
    }
}
