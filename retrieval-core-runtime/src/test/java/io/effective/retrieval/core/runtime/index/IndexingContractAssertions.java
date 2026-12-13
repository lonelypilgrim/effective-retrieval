package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public final class IndexingContractAssertions {
    private IndexingContractAssertions() {
    }

    public static void assertManifestCounts(
            IndexingManifest manifest,
            int expectedArtifactCount,
            Map<String, Integer> expectedKindCounts
    ) {
        assertThat(manifest.artifactCount()).isEqualTo(expectedArtifactCount);
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(expectedKindCounts);
    }

    public static void assertPluginStatuses(
            IndexingManifest manifest,
            Map<String, PluginRunStatus> expectedStatuses
    ) {
        assertThat(manifest.pluginStatuses())
                .extracting(PluginStatus::pluginId, PluginStatus::runStatus)
                .containsExactlyInAnyOrderElementsOf(expectedStatuses.entrySet().stream()
                        .map(entry -> org.assertj.core.groups.Tuple.tuple(entry.getKey(), entry.getValue()))
                        .toList());
    }

    public static void assertGenerationCoherence(Path projectRoot, IndexingManifest manifest) {
        assertThat(manifest.generationId()).isNotBlank();
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.artifactGenerationId()).isEqualTo(manifest.generationId());
        assertThat(snapshot.graphGenerationId()).isEqualTo(manifest.generationId());
        assertThat(new IndexingManifestStore().load(IndexingCoordinator.manifestPath(projectRoot)))
                .contains(manifest);
    }

    public static void assertDiagnosticCodes(List<Diagnostic> diagnostics, String... expectedCodes) {
        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly(expectedCodes);
    }
}
