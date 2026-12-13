package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 252 (T022): site 7 — {@link SnapshotBundleStore#export(Path, Path, String)} must STILL rethrow
 * the original outer {@code IOException} after the inner best-effort {@code deleteIfExists(tempTarget)}
 * cleanup runs (FR-004 — rethrow preserved). The inner cleanup FINE log is incidental and is NOT
 * asserted; this test pins ONLY rethrow preservation.
 *
 * <p>The stamped source can be exported, but an existing non-empty destination directory makes
 * the final atomic move fail.
 */
class SnapshotBundleStoreExportRethrowTest {

    @TempDir
    Path tmp;

    @Test
    void exportRethrowsOuterIoExceptionWhenMoveFails() throws IOException {
        Path project = tmp.resolve("project");
        SnapshotBundleTestFixtures.build(project, "exportMoveFailure");
        Path workspace = IndexingCoordinator.workspacePath(project);
        Path bundleTarget = tmp.resolve("bundle-dir");
        Files.createDirectories(bundleTarget);
        Path occupant = Files.writeString(bundleTarget.resolve("occupant"), "x");
        Path physicalTarget = bundleTarget.toRealPath();
        String temporaryPrefix = tmp.toRealPath().resolve(".snapshot-export-").toString();

        assertThatThrownBy(() -> new SnapshotBundleStore().export(workspace, bundleTarget, "sha256:abc"))
                .isInstanceOfSatisfying(FileSystemException.class, failure -> {
                    assertThat(failure.getFile()).startsWith(temporaryPrefix);
                    assertThat(failure.getOtherFile()).isEqualTo(physicalTarget.toString());
                });
        assertThat(occupant).hasContent("x");
        try (var files = Files.list(tmp)) {
            assertThat(files.toList()).containsExactlyInAnyOrder(project, bundleTarget);
        }
    }
}
