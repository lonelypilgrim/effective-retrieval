package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.testutil.GzipMembers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 502 (US1 AS3, RC-004): an index left by the merge-base build (both gzip files at level 6) is
 * read by the new build. An unchanged run is the ordinary NOOP. An edit is an ordinary incremental run that
 * rewrites both files at level 3, with the content a forced rebuild would give.
 *
 * <p>The merge-base files are made from this build's own output by {@link GzipMembers#reDeflate} at level
 * 6. {@code Level6ReferenceTest} and {@code FactCacheLevel6ReferenceTest} prove that is byte for byte what
 * the merge base writes. Each "new build" run uses {@link Fixture502#reopen}: fresh stores, as in a new JVM,
 * so no in-memory snapshot body from an earlier save can stand in for the file.
 */
class IndexingCoordinatorLevelUpgradeTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path root;

    private Path snapshotFile() {
        return IndexingCoordinator.graphSnapshotPath(root);
    }

    private Path cacheFile() {
        return FileFactCache.cachePath(IndexingCoordinator.workspacePath(root));
    }

    private static void rewriteAtLevelSix(Path file) throws Exception {
        Files.write(file, GzipMembers.reDeflate(Files.readAllBytes(file), 6));
    }

    private static boolean everyMemberAt(Path file, int level) throws Exception {
        List<byte[]> members = GzipMembers.split(Files.readAllBytes(file));
        return members.stream().allMatch(member -> GzipMembers.writtenAtLevel(member, level));
    }

    private static boolean has(IndexingManifest manifest, String code) {
        return manifest.diagnostics().stream().map(Diagnostic::code).anyMatch(code::equals);
    }

    /**
     * Index once, then leave the workspace as the merge-base build would have: both files at level 6, AND the
     * generation-publication receipt recording THOSE files' sizes. The merge base writes its receipt from
     * its own files, so its recorded sizes match them. Rewriting the files without the receipt would model a
     * state no build produces, and publication recovery would rightly refuse it.
     */
    private void indexAndDowngradeFiles() throws Exception {
        new Fixture502(root).coordinator.index(root, true);
        rewriteAtLevelSix(snapshotFile());
        rewriteAtLevelSix(cacheFile());
        Path receipt = GenerationPublication.receiptPath(IndexingCoordinator.workspacePath(root));
        ObjectNode json = (ObjectNode) JSON.readTree(receipt.toFile());
        assertThat(json.has("graphBytes") && json.has("cacheBytes")).isTrue();
        json.put("graphBytes", Files.size(snapshotFile()));
        json.put("cacheBytes", Files.size(cacheFile()));
        JSON.writeValue(receipt.toFile(), json);
        assertThat(everyMemberAt(snapshotFile(), 6)).isTrue();
        assertThat(everyMemberAt(cacheFile(), 6)).isTrue();
    }

    @Test
    void anUnchangedTreeOverMergeBaseFilesIsTheOrdinaryNoop() throws Exception {
        indexAndDowngradeFiles();
        byte[] snapshotBefore = Files.readAllBytes(snapshotFile());
        byte[] cacheBefore = Files.readAllBytes(cacheFile());

        IndexingManifest noop = Fixture502.reopen(root).coordinator.index(root, false);

        assertThat(has(noop, IndexDiagnosticCodes.INCREMENTAL_NOOP)).isTrue();
        assertThat(Files.readAllBytes(snapshotFile())).as("NOOP rewrites nothing").isEqualTo(snapshotBefore);
        assertThat(Files.readAllBytes(cacheFile())).isEqualTo(cacheBefore);
    }

    @Test
    void anEditOverMergeBaseFilesIsIncrementalAndRewritesBothAtLevelThree() throws Exception {
        indexAndDowngradeFiles();
        Fixture502 upgraded = Fixture502.reopen(root);
        upgraded.touch(Fixture502.NAMES.get(5));

        IndexingManifest edited = upgraded.coordinator.index(root, false);

        assertThat(has(edited, "index.incremental_reindex"))
                .as("the level-6 fact cache was read and used, not discarded").isTrue();
        assertThat(has(edited, "index.incremental_fallback")).isFalse();
        assertThat(everyMemberAt(snapshotFile(), 3)).isTrue();
        assertThat(everyMemberAt(cacheFile(), 3)).isTrue();
        assertThat(FileFactCache.load(IndexingCoordinator.workspacePath(root)).orElseThrow().entries())
                .hasSize(Fixture502.NAMES.size());
        GraphSnapshot incremental = new GraphSnapshotStore().load(snapshotFile());

        Fixture502.reopen(root).coordinator.index(root, true);
        GraphSnapshot forced = new GraphSnapshotStore().load(snapshotFile());
        assertThat(SnapshotSignature.digest(incremental.artifacts(), incremental.linksUnboundedScan()))
                .as("the incremental result over old files is the forced rebuild's graph")
                .isEqualTo(SnapshotSignature.digest(forced.artifacts(), forced.linksUnboundedScan()));
        assertThat(incremental.linkCount()).isEqualTo(30);
    }
}
