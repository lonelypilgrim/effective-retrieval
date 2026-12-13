package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.ServedView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 165 (the feature ORACLE): on an incremental reindex, ONLY the changed documents (the
 * content-fingerprint diff write-set) + evicted ids are re-written; the served Lucene index is
 * byte-identical to a full rebuild EXCEPT the per-document generationId (provenance). The write-set is
 * proven via the served per-doc generation seam (changed=run gen, unchanged=prior gen).
 *
 * <p>The decisive regressions: T012 the evidence-cap hole (a converging id re-written via its
 * duplicateOccurrenceCount even when the changed file's path sorts past the cap), T013 the cross-file
 * composition case (an artifact recomposed from a DIFFERENT changed file, its own evidence path
 * unchanged). Both FAIL under a provenance/source-path changed set and PASS under the fingerprint diff.
 */
class IncrementalLuceneCommitOracleTest {

    private static void write(Path root, String rel, String content) throws IOException {
        MultiPluginFixture.write(root, rel, content);
    }

    private List<RetrievalPlugin> nodePlugins() {
        return List.of(new NodeFixturePlugin());
    }

    // ---------------------------------------------------------------------------------------------
    // T011: write-set exactness + whole-corpus served byte-identity (gen excluded).
    // ---------------------------------------------------------------------------------------------

    /** A small node tree: one editable file (b.node) and several unrelated unchanged files. */
    private void seedBaseTree(Path proj) throws IOException {
        write(proj, "a.node", "A1|Alpha1|B1\nA2|Alpha2|\n");
        write(proj, "b.node", "B1|Bravo1|C1\nB2|Bravo2|\n");
        write(proj, "c.node", "C1|Charlie1|\nDUP|DupName|\n");
        write(proj, "d.node", "DUP|DupName|\n");
        write(proj, "e.node", "E1|Echo1|C1\nE2|Echo2|\n");
    }

    @Test
    void singleFileEditWritesOnlyChangedDocsAndIsByteIdenticalToFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        IncrementalOracleHarness.index(projA, nodePlugins()); // run 1: full + cache + fingerprints

        int corpusSize = IncrementalOracleHarness.captureServed(projA).size();
        assertThat(corpusSize).as("a non-trivial corpus so a small write-set is a real claim")
                .isGreaterThanOrEqualTo(8);

        // Edit ONE file: rename B1 (its name/searchableText change) — B1 is the only changed artifact.
        write(projA, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        String runGen = reindex.generationId();

        // The WRITTEN-ID SET (served per-doc gen == run gen) is exactly {B1} and is a hard subset of the
        // corpus (the rest kept their prior gen = NOT re-written).
        Set<String> written = IncrementalOracleHarness.writtenIdSet(projA, runGen);
        assertThat(written)
                .as("only the changed artifact's document is re-written, not the whole corpus")
                .containsExactly("test.node:B1");
        assertThat(written.size()).isLessThan(corpusSize);

        // Fresh FULL rebuild of the same edited tree (separate workspace, no cache).
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());

        // ALL served artifacts (read back by id) are byte-identical to the full rebuild EXCEPT generationId.
        Map<String, ServedView> servedIncremental = IncrementalOracleHarness.captureServedGenExcluded(projA);
        Map<String, ServedView> servedFull = IncrementalOracleHarness.captureServedGenExcluded(projB);
        assertThat(servedIncremental)
                .as("served Lucene artifacts (gen excluded) must equal a full rebuild's, ALL ids")
                .isEqualTo(servedFull);

        // The graph snapshot is byte-identical too (the 157 5-dim oracle, gen excluded).
        assertThat(IncrementalOracleHarness.capture(projA).artifactsById())
                .isEqualTo(IncrementalOracleHarness.capture(projB).artifactsById());
        assertThat(IncrementalOracleHarness.capture(projA).linksByKey())
                .isEqualTo(IncrementalOracleHarness.capture(projB).linksByKey());
    }

    // ---------------------------------------------------------------------------------------------
    // T012: the C1 regression — the evidence-cap hole. A converging id S is produced by >8 files; a
    // changed file NEWLY converges on S with a path past the cap → S's capped evidence does NOT carry
    // the changed file's path, but S's duplicateOccurrenceCount changes → the fingerprint re-writes S.
    // ---------------------------------------------------------------------------------------------

    @Test
    void evidenceCapHole_convergingSurvivorRewrittenViaDuplicateCount(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        // 10 files (f00..f09) all declare the SAME id S. Survivor = MIN sourceLocation (f00.node).
        // Each file ALSO declares its own unique id so it is a per-file-safe-owned editable file. The
        // editable file we touch is z_edit.node — it does NOT initially produce S.
        for (int i = 0; i < 10; i++) {
            String name = String.format("f%02d", i);
            write(projA, name + ".node", "S|SurvivorName|\n" + name + "_own|" + name + "Own|\n");
        }
        write(projA, "z_edit.node", "EDIT|EditName|\n");
        IncrementalOracleHarness.index(projA, nodePlugins()); // run 1: full + cache

        // Sanity: S survives, capped at 8 MERGED evidence, dupCount = 10 (10 producing files). Both the
        // merged-evidence cap and dupCount live in the GRAPH SNAPSHOT (neither is a stored Lucene field;
        // the served Lucene artifact carries a single synthesized primary-evidence entry).
        ServedView baseS = IncrementalOracleHarness.captureServed(projA).get("test.node:S");
        assertThat(baseS).as("the converging id S must exist after the full rebuild").isNotNull();
        List<String> baseMergedEvidence = IncrementalOracleHarness.capture(projA)
                .artifactsById().get("test.node:S").evidence();
        assertThat(IncrementalOracleHarness.capture(projA).artifactsById().get("test.node:S")
                .duplicateOccurrenceCount()).isEqualTo(10);
        assertThat(baseMergedEvidence).as("merged evidence is capped at 8").hasSize(8);
        // The capped evidence does NOT mention z_edit.node (it does not yet produce S).
        assertThat(baseMergedEvidence).noneMatch(e -> e.contains("z_edit.node"));

        // Edit z_edit.node so it NEWLY produces S. z_edit.node sorts LAST, so after re-sort+cap its path
        // does NOT enter the capped-8 evidence (the cap hole) — but S's dupCount goes 10 -> 11.
        write(projA, "z_edit.node", "EDIT|EditName|\nS|SurvivorName|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        String runGen = reindex.generationId();

        ServedView incS = IncrementalOracleHarness.captureServed(projA).get("test.node:S");
        List<String> incMergedEvidence = IncrementalOracleHarness.capture(projA)
                .artifactsById().get("test.node:S").evidence();
        // The cap-hole condition is genuinely exercised: z_edit.node's path is NOT in S's capped evidence,
        // so an evidence-source-path (provenance) changed set would MISS S — but its dupCount changed.
        assertThat(incMergedEvidence)
                .as("the changed file's path is hidden past the cap (provenance would miss it)")
                .noneMatch(e -> e.contains("z_edit.node"));
        // S WAS re-written (its served per-doc gen is the run gen) — the fingerprint caught the dupCount.
        assertThat(incS.generationId())
                .as("the converging survivor S must be re-written (dupCount changed), not left stale")
                .isEqualTo(runGen);
        assertThat(IncrementalOracleHarness.writtenIdSet(projA, runGen)).contains("test.node:S");

        // And S is byte-identical (gen excluded) to a full rebuild: dupCount 11 + correct capped evidence.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());
        ServedView fullS = IncrementalOracleHarness.captureServed(projB).get("test.node:S");
        assertThat(IncrementalOracleHarness.capture(projA).artifactsById().get("test.node:S")
                .duplicateOccurrenceCount())
                .as("the survivor's duplicateOccurrenceCount changed 10 -> 11 (the fingerprint signal)")
                .isEqualTo(11);
        assertThat(incS.withoutGeneration()).isEqualTo(fullS.withoutGeneration());
        // Whole-corpus parity (gen excluded) too.
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(projA))
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projB));
    }

    // ---------------------------------------------------------------------------------------------
    // T013: cross-file content composition (case iv). comp:CHILD's content is composed from the PARENT
    // line in a DIFFERENT file; comp:CHILD's evidence path is the CHILD's file. Edit the PARENT file →
    // comp:CHILD's content changes but its evidence path does not → provenance misses it; fingerprint
    // catches it.
    // ---------------------------------------------------------------------------------------------

    @Test
    void crossFileComposition_recomposedArtifactRewritten(@TempDir Path a, @TempDir Path b)
            throws IOException {
        List<RetrievalPlugin> plugins = List.of(new NodeFixturePlugin(), new CompositionFixturePlugin());
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        // parent.node holds the PARENT line (composed into the child's content). child.node holds CHILD
        // (owns comp:CHILD + its evidence path). Editing parent.node is a single-file safe-owned MODIFY.
        write(projA, "parent.node", "PARENT|ParentV1|\n");
        write(projA, "child.node", "CHILD|ChildEndpoint|\n");
        write(projA, "filler.node", "F1|Filler1|\n");
        IncrementalOracleHarness.index(projA, plugins); // run 1: full

        ServedView baseChild = IncrementalOracleHarness.captureServed(projA).get("comp.endpoint:ChildEndpoint");
        assertThat(baseChild).as("the composed comp:CHILD artifact must exist").isNotNull();
        assertThat(baseChild.searchableText()).isEqualTo("ParentV1/ChildEndpoint");
        // comp:CHILD's evidence path is the CHILD's file, NOT the parent file (the cross-file hole).
        assertThat(baseChild.evidence()).allMatch(e -> e.contains("child.node"));
        assertThat(baseChild.evidence()).noneMatch(e -> e.contains("parent.node"));

        // Edit the PARENT file → comp:CHILD's composed content changes, but its evidence path stays child.node.
        write(projA, "parent.node", "PARENT|ParentV2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, plugins);
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        String runGen = reindex.generationId();

        ServedView incChild = IncrementalOracleHarness.captureServed(projA).get("comp.endpoint:ChildEndpoint");
        assertThat(incChild.searchableText())
                .as("comp:CHILD must be recomposed from the changed parent file")
                .isEqualTo("ParentV2/ChildEndpoint");
        assertThat(incChild.evidence())
                .as("comp:CHILD's evidence path is still child.node (provenance/source-path would miss it)")
                .allMatch(e -> e.contains("child.node"));
        // comp:CHILD WAS re-written (run gen) — the fingerprint caught the cross-file content change.
        assertThat(incChild.generationId()).isEqualTo(runGen);
        assertThat(IncrementalOracleHarness.writtenIdSet(projA, runGen)).contains("comp.endpoint:ChildEndpoint");

        // Byte-identical (gen excluded) to a full rebuild of the edited tree.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins);
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(projA))
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projB));
    }

    // ---------------------------------------------------------------------------------------------
    // T014: a dedup SURVIVOR touched by a DIFFERENT changed file. DUP is produced by c.node + d.node;
    // its survivor sourceLocation is c.node (min). Edit d.node so DUP's NAME there changes — the
    // survivor's merged evidence shifts though d.node is NOT the survivor's own file → survivor re-written.
    // ---------------------------------------------------------------------------------------------

    @Test
    void dedupSurvivorTouchedByDifferentChangedFileIsRewritten(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        // DUP appears in c.node (survivor, min sourceLocation) and d.node. Editing d.node changes DUP's
        // d.node-sourced evidence snippet (name), so the survivor's merged-evidence list shifts.
        write(projA, "c.node", "C1|Charlie1|\nDUP|DupName|\n");
        write(projA, "d.node", "DUP|DupNameD|\nD1|Delta1|\n");
        write(projA, "e.node", "E1|Echo1|\n");
        IncrementalOracleHarness.index(projA, nodePlugins());

        ServedView baseDup = IncrementalOracleHarness.captureServed(projA).get("test.node:DUP");
        assertThat(baseDup).isNotNull();
        assertThat(baseDup.sourceLocation()).as("survivor is the min-sourceLocation occurrence (c.node)")
                .isEqualTo("c.node");

        // Edit d.node: change DUP's name there (a different file than the survivor's c.node).
        write(projA, "d.node", "DUP|DupNameD_CHANGED|\nD1|Delta1|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        String runGen = reindex.generationId();

        // The survivor DUP (owned by the UNCHANGED c.node) IS re-written because its merged evidence shifted.
        assertThat(IncrementalOracleHarness.writtenIdSet(projA, runGen)).contains("test.node:DUP");
        ServedView incDup = IncrementalOracleHarness.captureServed(projA).get("test.node:DUP");
        assertThat(incDup.generationId()).isEqualTo(runGen);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());
        ServedView fullDup = IncrementalOracleHarness.captureServed(projB).get("test.node:DUP");
        assertThat(incDup.withoutGeneration()).isEqualTo(fullDup.withoutGeneration());
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(projA))
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projB));
    }

    // ---------------------------------------------------------------------------------------------
    // T020 (US2): cold-start FRESH + commit-gen coherence after an incremental reindex.
    // ---------------------------------------------------------------------------------------------

    @Test
    void coldStartFreshAfterIncremental_commitGenMatchesRunAndSnapshot(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seedBaseTree(proj);
        IncrementalOracleHarness.index(proj, nodePlugins());
        write(proj, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        // The COMMIT (index-level) generation advances to the run gen (the freshness/drift pointer).
        String commitGen = IncrementalOracleHarness.servedCommitGeneration(proj);
        assertThat(commitGen).as("the served commit generation must equal the just-run generation")
                .isEqualTo(reindex.generationId());
        // The graph snapshot's top-level generation matches too → cold-start drift reports FRESH.
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(proj));
        assertThat(snapshot.graphGenerationId())
                .as("snapshot generation == commit generation == run generation → FRESH, no drift")
                .isEqualTo(reindex.generationId());
    }

    // ---------------------------------------------------------------------------------------------
    // T021 (US2): per-doc provenance generation — changed=run gen, unchanged=prior gen.
    // ---------------------------------------------------------------------------------------------

    @Test
    void perDocProvenanceGeneration_changedRunGen_unchangedPriorGen(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seedBaseTree(proj);
        IndexingManifest full = IncrementalOracleHarness.index(proj, nodePlugins());
        String priorGen = full.generationId();
        // After the full rebuild EVERY doc carries the full-run gen (uniform).
        IncrementalOracleHarness.captureServed(proj).forEach((id, view) ->
                assertThat(view.generationId()).as("full rebuild stamps every doc uniformly").isEqualTo(priorGen));

        write(proj, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, nodePlugins());
        String runGen = reindex.generationId();
        assertThat(runGen).isNotEqualTo(priorGen);

        Map<String, ServedView> served = IncrementalOracleHarness.captureServed(proj);
        // The CHANGED artifact carries the new run gen.
        assertThat(served.get("test.node:B1").generationId())
                .as("a changed artifact carries the run generation").isEqualTo(runGen);
        // An UNCHANGED artifact retains its PRIOR generation (provenance).
        assertThat(served.get("test.node:A1").generationId())
                .as("an unchanged artifact retains its prior generation (provenance)").isEqualTo(priorGen);
        assertThat(served.get("test.node:DUP").generationId()).isEqualTo(priorGen);
    }

    // ---------------------------------------------------------------------------------------------
    // T030 (US3): conservative fallback — prior fingerprints absent → full-union write (all docs run gen).
    // ---------------------------------------------------------------------------------------------

    @Test
    void conservativeFallback_absentFingerprints_writesFullUnionUniformGen(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seedBaseTree(proj);
        IncrementalOracleHarness.index(proj, nodePlugins()); // run 1: full

        // Strip committedContentFingerprints from the persisted cache to simulate a pre-feature cache,
        // invalidating the receipt's size proof and forcing a verified full rebuild.
        stripFingerprintsFromCache(proj);

        write(proj, "b.node", "B1|Bravo1RENAMED|C1\nB2|Bravo2|\n");
        IndexingManifest reindex = IncrementalOracleHarness.index(proj, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        String runGen = reindex.generationId();

        // Full-union fallback: EVERY served document carries the run gen (uniform), like a full rebuild.
        Set<String> allIds = new TreeSet<>(IncrementalOracleHarness.captureServed(proj).keySet());
        Set<String> written = IncrementalOracleHarness.writtenIdSet(proj, runGen);
        assertThat(written).as("the conservative fallback re-writes the full union (every id at the run gen)")
                .isEqualTo(allIds);

        // Still byte-identical (gen excluded) to a full rebuild.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(proj, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(proj))
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projB));
    }

    /** Rewrites the persisted fact cache with the committedContentFingerprints map emptied. */
    private void stripFingerprintsFromCache(Path proj) throws IOException {
        Path cache = IndexingCoordinator.workspacePath(proj).resolve("fact-cache.json.gz");
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode root;
        try (java.io.InputStream raw = Files.newInputStream(cache);
                java.io.InputStream in = new java.util.zip.GZIPInputStream(raw)) {
            root = mapper.readTree(in);
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode) root).remove("committedContentFingerprints");
        try (java.io.OutputStream out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(cache))) {
            out.write(mapper.writeValueAsBytes(root));
        }
    }

    // ---------------------------------------------------------------------------------------------
    // T031 (US3): determinism — two consecutive incremental edits, each a deterministic small write-set
    // and each served index gen-excluded byte-identical to a full rebuild.
    // ---------------------------------------------------------------------------------------------

    @Test
    void twoConsecutiveIncrementalEditsAreDeterministicAndByteIdentical(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seedBaseTree(projA);
        IncrementalOracleHarness.index(projA, nodePlugins()); // run 1: full

        write(projA, "b.node", "B1|Bravo1FIRST|C1\nB2|Bravo2|\n");
        IndexingManifest first = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(first)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(IncrementalOracleHarness.writtenIdSet(projA, first.generationId()))
                .as("first edit re-writes only the changed artifact")
                .containsExactly("test.node:B1");

        write(projA, "b.node", "B1|Bravo1SECOND|C1\nB2|Bravo2|\n");
        IndexingManifest second = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(IncrementalOracleHarness.writtenIdSet(projA, second.generationId()))
                .as("second edit (chained off the incremental cache) re-writes only the changed artifact")
                .containsExactly("test.node:B1");

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(projA))
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projB));
    }
}
