package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T025/FR-011/FR-020/SC-005): the incremental manifest follows the same contract as a
 * full rebuild — equal artifact/link counts, kindCounts, linkTypeCounts, per-plugin statuses — with a
 * FRESH generationId. The no-op keeps the PRIOR generation FRESH (no new generationId). Snapshot
 * determinism: repeating a full rebuild yields identical captures.
 */
class ManifestGenerationParityTest {

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void seed(Path proj) throws IOException {
        write(proj, "a.node", "A1|Alpha1|B1\nA2|Alpha2|\n");
        write(proj, "b.node", "B1|Bravo1|A1\nB2|Bravo2|\n");
    }

    @Test
    void incrementalManifestCountsAndStatusesEqualAFullRebuildWithFreshGenerationId(
            @TempDir Path a, @TempDir Path b) throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seed(projA);
        IndexingManifest baseline = IncrementalOracleHarness.index(projA, IncrementalOracleHarness.nodePlugins());

        // Single-file MODIFY → incremental.
        write(projA, "b.node", "B1|Bravo1RENAMED|A1\nB2|Bravo2|\n");
        IndexingManifest incremental = IncrementalOracleHarness.index(projA, IncrementalOracleHarness.nodePlugins());
        assertThat(incremental.diagnostics())
                .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_REINDEX));

        // Fresh full rebuild of the edited tree.
        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IndexingManifest full = IncrementalOracleHarness.index(projB, IncrementalOracleHarness.nodePlugins());

        assertThat(incremental.artifactCount()).isEqualTo(full.artifactCount());
        assertThat(incremental.linkCount()).isEqualTo(full.linkCount());
        assertThat(incremental.graphLinkCount()).isEqualTo(full.graphLinkCount());
        assertThat(incremental.kindCounts()).isEqualTo(full.kindCounts());
        assertThat(incremental.linkTypeCounts()).isEqualTo(full.linkTypeCounts());
        assertThat(incremental.activePlugins()).isEqualTo(full.activePlugins());
        // Per-plugin artifact/link counts equal (the reloaded cached artifacts are attributed correctly).
        assertThat(incremental.pluginStatuses()).hasSameSizeAs(full.pluginStatuses());
        assertThat(incremental.pluginStatuses().get(0).artifactCount())
                .isEqualTo(full.pluginStatuses().get(0).artifactCount());

        // A FRESH generationId on the incremental run (a real run, not a no-op), distinct from baseline.
        assertThat(incremental.generationId()).isNotBlank().isNotEqualTo(baseline.generationId());
    }

    @Test
    void noOpRunKeepsThePriorGenerationFreshWithoutMintingANewId(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        IndexingManifest first = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());

        // No file change, unchanged profile → a fast no-op reporting the EXISTING generation FRESH.
        IndexingManifest noop = IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        assertThat(noop.diagnostics())
                .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        // The generationId is UNCHANGED (no new id minted), and counts are preserved.
        assertThat(noop.generationId()).isEqualTo(first.generationId());
        assertThat(noop.artifactCount()).isEqualTo(first.artifactCount());
        assertThat(noop.linkCount()).isEqualTo(first.linkCount());
    }

    /**
     * Feature 157 FR-001: BOTH paths persist the fact cache -- if the incremental path did not, the
     * next run could never go incremental.
     *
     * <p>Feature 356 removed this test's referrer-index assertions along with the structure they read.
     * The claim above was always the load-bearing one; the referrer assertions rode along on a field
     * nothing consumed. It is now made over the per-file links themselves, which is strictly stronger:
     * the deleted index was a FOLD over exactly these links, so asserting the links round-trip asserts
     * everything the index could have told us about a file the cache still has an entry for -- the
     * property measured across 27 corpora in this feature's spec (E2).
     */
    @Test
    void bothPathsPersistTheFactCacheWithItsPerFileLinks(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        seed(proj);
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        var afterFull = io.effective.retrieval.core.runtime.index.FileFactCache.load(
                io.effective.retrieval.core.runtime.index.IndexingCoordinator.workspacePath(proj));
        assertThat(afterFull).isPresent();
        assertThat(afterFull.get().entries()).containsKeys("a.node", "b.node");
        // a.node references B1 and b.node references A1 -- the same two facts the referrer index used
        // to carry, read off the links they were derived from.
        assertThat(targetsOf(afterFull.get(), "a.node")).contains("test.node:B1");
        assertThat(targetsOf(afterFull.get(), "b.node")).contains("test.node:A1");

        // The incremental path ALSO writes the cache.
        write(proj, "b.node", "B1|Bravo1RENAMED|A1\nB2|Bravo2|\n");
        IncrementalOracleHarness.index(proj, IncrementalOracleHarness.nodePlugins());
        var afterIncremental = io.effective.retrieval.core.runtime.index.FileFactCache.load(
                io.effective.retrieval.core.runtime.index.IndexingCoordinator.workspacePath(proj));
        assertThat(afterIncremental).isPresent();
        assertThat(afterIncremental.get().entries()).containsKeys("a.node", "b.node");
        assertThat(targetsOf(afterIncremental.get(), "b.node")).contains("test.node:A1");
    }

    /** The link targets a file emits, per the persisted per-file links. */
    private static java.util.List<String> targetsOf(
            io.effective.retrieval.core.runtime.index.FileFactCache.CacheContents contents, String relpath) {
        return contents.entries().get(relpath).rawLinks().stream()
                .map(io.effective.retrieval.core.api.model.Link::targetId).toList();
    }

    @Test
    void fullRebuildSnapshotIsDeterministicAcrossRepeats(@TempDir Path a, @TempDir Path b) throws IOException {
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seed(projA);
        IncrementalOracleHarness.index(projA, IncrementalOracleHarness.nodePlugins());
        IncrementalOracleHarness.IndexCapture first = IncrementalOracleHarness.capture(projA);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        seed(projB);
        IncrementalOracleHarness.index(projB, IncrementalOracleHarness.nodePlugins());
        IncrementalOracleHarness.IndexCapture second = IncrementalOracleHarness.capture(projB);

        assertThat(first.artifactsById()).isEqualTo(second.artifactsById());
        assertThat(first.linksByKey()).isEqualTo(second.linksByKey());
    }
}
