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

/**
 * Feature 107 T003: the manifest's new validation-summary fields ({@code linkCount}, {@code linkTypeCounts},
 * {@code activePlugins}, {@code elapsedMillis}) round-trip through {@code save}→{@code load} with exact
 * values; the convenience constructors default them; and the negative invariants are enforced.
 */
class IndexingManifestSummaryFieldsTest {
    @TempDir
    Path tempDir;

    @Test
    void canonicalConstructorRoundTripsNewFieldsExactly() {
        Path file = tempDir.resolve(".effective-retrieval/index-manifest.json");
        IndexingManifest manifest = new IndexingManifest(
                "generation-107", 4,
                Map.of("java.class", 3, "db.table", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 3, 2, List.of())),
                List.of(diagnostic("index.no_plugins", DiagnosticSeverity.INFO)),
                List.of(new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100)),
                "2026-06-02T03:00:00Z",
                Map.of("module-a", 4),
                Map.of("java", List.of("src/main/java")),
                7,
                Map.of("reads", 5, "configured_as", 2),
                List.of("java-source", "spring-beans"),
                12_345L);
        IndexingManifestStore store = new IndexingManifestStore();

        store.save(file, manifest);
        IndexingManifest loaded = store.load(file).orElseThrow();

        assertThat(loaded).isEqualTo(manifest);
        assertThat(loaded.linkCount()).isEqualTo(7);
        assertThat(loaded.linkTypeCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("reads", 5, "configured_as", 2));
        assertThat(loaded.activePlugins()).containsExactly("java-source", "spring-beans");
        assertThat(loaded.elapsedMillis()).isEqualTo(12_345L);
    }

    @Test
    void convenienceConstructorsDefaultNewFieldsToZeroAndEmpty() {
        IndexingManifest sixArg = new IndexingManifest("generation-107", 1,
                Map.of("java.class", 1),
                List.of(new PluginStatus("java-source", "0.1.0", PluginRunStatus.COMPLETED, 1, 0, List.of())),
                List.of(),
                "2026-06-02T03:00:00Z");
        IndexingManifest eightArg = new IndexingManifest("generation-107", 1,
                Map.of("java.class", 1),
                List.of(),
                List.of(),
                "2026-06-02T03:00:00Z",
                Map.of("module-a", 1),
                Map.of("java", List.of("src")));

        for (IndexingManifest manifest : List.of(sixArg, eightArg)) {
            assertThat(manifest.linkCount()).isZero();
            assertThat(manifest.linkTypeCounts()).isEmpty();
            assertThat(manifest.activePlugins()).isEmpty();
            assertThat(manifest.elapsedMillis()).isZero();
        }
    }

    @Test
    void defaultedNewFieldsStillSaveAndLoad() {
        Path file = tempDir.resolve("index-manifest.json");
        IndexingManifest manifest = new IndexingManifest("generation-107", 0,
                Map.of(), List.of(), List.of(), "2026-06-02T03:00:00Z");
        IndexingManifestStore store = new IndexingManifestStore();

        store.save(file, manifest);

        assertThat(store.load(file)).contains(manifest);
    }

    @Test
    void olderManifestWithoutNewFieldsLoadsWithDefaults() throws Exception {
        Path file = tempDir.resolve("index-manifest.json");
        Files.writeString(file, """
                {
                  "generationId": "generation-legacy",
                  "artifactCount": 2,
                  "kindCounts": {"java.class": 2},
                  "pluginStatuses": [],
                  "diagnostics": [],
                  "diagnosticSummaries": [],
                  "completedAt": "2026-05-17T02:00:00Z",
                  "rootOriginCounts": {},
                  "profileRoots": {}
                }
                """);
        IndexingManifestStore store = new IndexingManifestStore();

        IndexingManifest loaded = store.load(file).orElseThrow();

        assertThat(loaded.generationId()).isEqualTo("generation-legacy");
        assertThat(loaded.artifactCount()).isEqualTo(2);
        assertThat(loaded.linkCount()).isZero();
        assertThat(loaded.linkTypeCounts()).isEmpty();
        assertThat(loaded.activePlugins()).isEmpty();
        assertThat(loaded.elapsedMillis()).isZero();
    }

    @Test
    void negativeLinkCountIsRejected() {
        assertThatThrownBy(() -> new IndexingManifest("generation-107", 0, Map.of(), List.of(), List.of(),
                List.of(), "2026-06-02T03:00:00Z", Map.of(), Map.of(), -1, Map.of(), List.of(), 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("linkCount");
    }

    @Test
    void negativeElapsedMillisIsRejected() {
        assertThatThrownBy(() -> new IndexingManifest("generation-107", 0, Map.of(), List.of(), List.of(),
                List.of(), "2026-06-02T03:00:00Z", Map.of(), Map.of(), 0, Map.of(), List.of(), -5L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("elapsedMillis");
    }

    @Test
    void negativeLinkTypeCountValueIsRejected() {
        Map<String, Integer> badCounts = new java.util.HashMap<>();
        badCounts.put("reads", -3);
        assertThatThrownBy(() -> new IndexingManifest("generation-107", 0, Map.of(), List.of(), List.of(),
                List.of(), "2026-06-02T03:00:00Z", Map.of(), Map.of(), 0, badCounts, List.of(), 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(">= 0");
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, "message", List.of(), null, List.of(),
                "inspect", "generation-107", "indexing-coordinator");
    }
}
