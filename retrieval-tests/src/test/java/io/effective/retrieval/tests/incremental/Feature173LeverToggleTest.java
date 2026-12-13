package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (FR-X1 / T033 + T018): each lever toggled OFF yields the SAME served result as ON
 * (correctness invariant — the lever changes only when/how-eagerly/whether, never WHAT). Also covers a
 * union-CHANGING edit (lever a re-serializes, load-back still equals a full rebuild).
 */
class Feature173LeverToggleTest {

    private List<RetrievalPlugin> nodePlugins() {
        return List.of(new NodeFixturePlugin());
    }

    private static void write(Path root, String rel, String content) throws IOException {
        MultiPluginFixture.write(root, rel, content);
    }

    private void seed(Path proj) throws IOException {
        write(proj, "a.node", "A1|Alpha1|B1\n");
        write(proj, "b.node", "B1|Bravo1|C1\n");
        write(proj, "c.node", "C1|Charlie1|\n");
    }

    private void indexWithLevers(Path projectRoot, boolean a, boolean b, boolean c) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        IndexingCoordinator coordinator = new IndexingCoordinator(search, new GraphSnapshotStore(),
                new IndexingManifestStore(), nodePlugins());
        coordinator.setLeverASnapshotBodyReuseEnabled(a);
        coordinator.setLeverBStreamingCacheLoadEnabled(b);
        coordinator.setLeverCClusterProjectionReuseEnabled(c);
        coordinator.index(projectRoot);
    }

    @Test
    void allLeversOffYieldsSameServedResultAsAllOn(@TempDir Path on, @TempDir Path off) throws IOException {
        Path projOn = on.resolve("proj");
        Files.createDirectories(projOn);
        seed(projOn);
        indexWithLevers(projOn, true, true, true);
        write(projOn, "b.node", "B1|Bravo1RENAMED|C1\n");
        indexWithLevers(projOn, true, true, true);

        Path projOff = off.resolve("proj");
        Files.createDirectories(projOff);
        seed(projOff);
        indexWithLevers(projOff, false, false, false);
        write(projOff, "b.node", "B1|Bravo1RENAMED|C1\n");
        indexWithLevers(projOff, false, false, false);

        assertThat(IncrementalOracleHarness.captureServedGenExcluded(projOn))
                .as("levers ON == levers OFF: served result identical (FR-X1)")
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projOff));
        assertThat(IncrementalOracleHarness.capture(projOn).artifactsById())
                .isEqualTo(IncrementalOracleHarness.capture(projOff).artifactsById());
    }

    @Test
    void unionChangingEditReSerializesAndLoadBackEqualsFullRebuild(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // An edit that adds a NEW artifact (changes the union) → the snapshot body MUST re-serialize and
        // the load-back still equals a full rebuild of the edited tree (FR-A1 changed-portion path).
        Path projA = a.resolve("proj");
        Files.createDirectories(projA);
        seed(projA);
        IncrementalOracleHarness.index(projA, nodePlugins());
        write(projA, "b.node", "B1|Bravo1|C1\nBNEW|BravoNew|\n");
        var reindex = IncrementalOracleHarness.index(projA, nodePlugins());
        assertThat(IncrementalOracleHarness.runType(reindex)).isEqualTo(RunType.INCREMENTAL_REINDEX);

        Path projB = b.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, nodePlugins());
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(projA))
                .as("union-changing edit: load-back byte-identical to a full rebuild")
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(projB));
        assertThat(IncrementalOracleHarness.capture(projA).artifactsById())
                .containsKey("test.node:BNEW");
    }
}
