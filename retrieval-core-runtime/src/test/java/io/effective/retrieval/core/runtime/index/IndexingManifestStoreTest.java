package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IndexingManifestStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void loadReturnsEmptyWhenManifestFileIsMissing() {
        IndexingManifestStore store = new IndexingManifestStore();

        assertThat(store.load(tempDir.resolve("missing/index-manifest.json"))).isEmpty();
    }

    @Test
    void saveAndLoadPreservesManifestFieldsExactly() {
        Path file = tempDir.resolve(".effective-retrieval/index-manifest.json");
        IndexingManifest manifest = new IndexingManifest("generation-007", 3,
                Map.of("java.class", 2, "spring.bean", 1),
                List.of(pluginStatus(PluginRunStatus.PARTIAL)),
                List.of(diagnostic("index.no_plugins", DiagnosticSeverity.INFO)),
                List.of(new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100)),
                "2026-05-17T02:00:00Z", Map.of(), Map.of());
        IndexingManifestStore store = new IndexingManifestStore();

        store.save(file, manifest);

        assertThat(store.load(file)).contains(manifest);
    }

    @Test
    void loadLegacyManifestWithoutDiagnosticSummariesDefaultsManifestAndPluginStatusToEmptyLists() throws Exception {
        Path file = tempDir.resolve("index-manifest.json");
        Files.writeString(file, """
                {
                  "generationId": "generation-legacy",
                  "artifactCount": 0,
                  "kindCounts": {},
                  "pluginStatuses": [
                    {
                      "pluginId": "java-source",
                      "version": "0.1.0",
                      "runStatus": "COMPLETED",
                      "artifactCount": 1,
                      "linkCount": 2,
                      "diagnostics": []
                    }
                  ],
                  "diagnostics": [],
                  "completedAt": "2026-05-17T02:00:00Z",
                  "rootOriginCounts": {},
                  "profileRoots": {}
                }
                """);
        IndexingManifestStore store = new IndexingManifestStore();

        IndexingManifest manifest = store.load(file).orElseThrow();

        assertThat(manifest.diagnosticSummaries()).isEmpty();
        assertThat(manifest.pluginStatuses()).singleElement().satisfies(status -> {
            assertThat(status.pluginId()).isEqualTo("java-source");
            assertThat(status.diagnosticSummaries()).isEmpty();
        });
    }

    @Test
    void corruptJsonRaisesIndexingExceptionWithFilePath() throws Exception {
        Path file = tempDir.resolve("index-manifest.json");
        Files.writeString(file, "{not-json");
        IndexingManifestStore store = new IndexingManifestStore();

        assertThatThrownBy(() -> store.load(file))
                .isInstanceOf(IndexingException.class)
                .hasMessageContaining("index-manifest.json");
    }

    @Test
    void pluginStatusPreservesZeroArtifactsDiagnosticsAndAllRunStates() {
        Diagnostic diagnostic = diagnostic("index.extractor_failed", DiagnosticSeverity.WARN);
        PluginStatus completed = new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED,
                0, 0, List.of());
        PluginStatus partial = new PluginStatus("spring-beans", "0.1.0", PluginRunStatus.PARTIAL,
                2, 1, List.of(diagnostic));
        PluginStatus failed = new PluginStatus("sql-schema", "0.1.0", PluginRunStatus.FAILED,
                0, 0, List.of(diagnostic));

        IndexingManifest manifest = manifest(List.of(completed, partial, failed));

        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::pluginId)
                .containsExactly("java-source", "spring-beans", "sql-schema");
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::runStatus)
                .containsExactly(PluginRunStatus.COMPLETED, PluginRunStatus.PARTIAL, PluginRunStatus.FAILED);
        assertThat(manifest.pluginStatuses().getFirst().artifactCount()).isEqualTo(0);
        assertThat(manifest.pluginStatuses().get(1).diagnostics()).containsExactly(diagnostic);
    }

    private IndexingManifest manifest(List<PluginStatus> statuses) {
        Diagnostic diagnostic = diagnostic("index.no_plugins", DiagnosticSeverity.INFO);
        return new IndexingManifest("generation-007", 3, Map.of("java.class", 2, "spring.bean", 1),
                statuses, List.of(diagnostic), "2026-05-17T02:00:00Z");
    }

    private PluginStatus pluginStatus(PluginRunStatus runStatus) {
        return new PluginStatus("java-source", "0.1.0", runStatus, 3, 2,
                List.of(diagnostic("index.extractor_failed", DiagnosticSeverity.WARN)),
                List.of(new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100)));
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, "message", List.of(), null, List.of(),
                "inspect plugin", "generation-007", "indexing-coordinator");
    }
}
