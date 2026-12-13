package io.effective.retrieval.core.runtime.index;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the path-helper outputs for graph + cluster snapshots so a downstream
 * refactor cannot silently move them out from under 059's query-time path
 * (research R9, FR-002).
 */
class IndexingCoordinatorPathHelpersTest {

    private final Path projectRoot = Path.of("/tmp/sample-project");

    @Test
    void workspacePathIsTheHiddenWorkspaceUnderProjectRoot() {
        assertThat(IndexingCoordinator.workspacePath(projectRoot))
                .isEqualTo(projectRoot.resolve(".effective-retrieval"));
    }

    @Test
    void graphSnapshotPathLandsInsideWorkspace() {
        assertThat(IndexingCoordinator.graphSnapshotPath(projectRoot))
                .isEqualTo(projectRoot.resolve(".effective-retrieval").resolve("graph-snapshot.json"));
    }

    @Test
    void clusterSnapshotPathLandsInsideWorkspace() {
        assertThat(IndexingCoordinator.clusterSnapshotPath(projectRoot))
                .isEqualTo(projectRoot.resolve(".effective-retrieval").resolve("cluster-snapshot.json"));
    }

    @Test
    void manifestPathLandsInsideWorkspace() {
        assertThat(IndexingCoordinator.manifestPath(projectRoot))
                .isEqualTo(projectRoot.resolve(".effective-retrieval").resolve("index-manifest.json"));
    }
}
