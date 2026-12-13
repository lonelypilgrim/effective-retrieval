package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IndexingManifestValidationTest {
    @TempDir
    Path tempDir;

    @Test
    void manifestRejectsMissingIdentityNegativeCountsAndMissingTimestamp() {
        assertThatThrownBy(() -> new IndexingManifest("", 1, Map.of(), List.of(), List.of(), "now"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("generationId is required");
        assertThatThrownBy(() -> new IndexingManifest("generation-007", -1, Map.of(), List.of(), List.of(), "now"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("artifactCount must be >= 0");
        assertThatThrownBy(() -> new IndexingManifest("generation-007", 0, Map.of(), List.of(), List.of(), " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("completedAt is required");
    }

    @Test
    void pluginStatusRejectsInvalidIdentityAndNegativeCounts() {
        assertThatThrownBy(() -> new PluginStatus("", "0.1.0", PluginRunStatus.COMPLETED, 0, 0, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pluginId is required");
        assertThatThrownBy(() -> new PluginStatus("java-source", "", PluginRunStatus.COMPLETED, 0, 0, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("version is required");
        assertThatThrownBy(() -> new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, -1, 0, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("artifactCount must be >= 0");
        assertThatThrownBy(() -> new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 0, -1, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("linkCount must be >= 0");
    }

    @Test
    void manifestCollectionsAreDefensiveCopies() {
        java.util.ArrayList<PluginStatus> statuses = new java.util.ArrayList<>();
        statuses.add(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 1, 0, List.of()));
        java.util.ArrayList<Diagnostic> diagnostics = new java.util.ArrayList<>();
        diagnostics.add(diagnostic("index.note"));
        java.util.HashMap<String, Integer> kindCounts = new java.util.HashMap<>();
        kindCounts.put("java.class", 1);
        java.util.HashMap<String, Integer> rootOriginCounts = new java.util.HashMap<>();
        rootOriginCounts.put("maven-inferred", 2);
        java.util.HashMap<String, List<String>> profileRoots = new java.util.HashMap<>();
        profileRoots.put("java.source", new java.util.ArrayList<>(List.of("orders/src/main/java")));

        IndexingManifest manifest = new IndexingManifest("generation-007", 1, kindCounts, statuses,
                diagnostics, "2026-05-17T02:00:00Z", rootOriginCounts, profileRoots);
        statuses.clear();
        diagnostics.clear();
        kindCounts.clear();
        rootOriginCounts.clear();
        profileRoots.get("java.source").clear();
        profileRoots.clear();

        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 1));
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::pluginId).containsExactly("java-source");
        assertThat(manifest.diagnostics()).extracting(Diagnostic::code).containsExactly("index.note");
        assertThat(manifest.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("maven-inferred", 2));
        assertThat(manifest.profileRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of("orders/src/main/java")));
    }

    @Test
    void oldManifestConstructorKeepsEmptyRootMetadataForCompatibility() {
        IndexingManifest manifest = new IndexingManifest("generation-007", 1, Map.of("java.class", 1),
                List.of(), List.of(), "2026-05-17T02:00:00Z");

        assertThat(manifest.rootOriginCounts()).isEmpty();
        assertThat(manifest.profileRoots()).isEmpty();
    }

    @Test
    void storeOverwritesManifestAndDoesNotLeaveTempFilesAfterSuccessfulSave() throws Exception {
        IndexingManifestStore store = new IndexingManifestStore();
        Path file = tempDir.resolve(".effective-retrieval/index-manifest.json");
        IndexingManifest first = new IndexingManifest("generation-old", 1, Map.of("java.class", 1),
                List.of(), List.of(), "2026-05-17T01:00:00Z");
        IndexingManifest second = new IndexingManifest("generation-new", 2, Map.of("java.class", 2),
                List.of(), List.of(diagnostic("index.note")), "2026-05-17T02:00:00Z");

        store.save(file, first);
        store.save(file, second);

        assertThat(store.load(file)).contains(second);
        try (var files = Files.list(file.getParent())) {
            assertThat(files.map(path -> path.getFileName().toString()).filter(name -> name.endsWith(".tmp")))
                    .isEmpty();
        }
    }

    private Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, "message", List.of(), null, List.of(),
                "inspect", "generation-007", "manifest-test");
    }
}
