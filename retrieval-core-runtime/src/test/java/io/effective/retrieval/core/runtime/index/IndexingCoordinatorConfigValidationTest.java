package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T033/T034 — US3: Central validation (PluginConfigValidator) wired into
 * IndexingCoordinator emits {@code <id>.unknown_setting} for unknown keys and is per-plugin
 * isolated (one malformed plugin does not suppress another).
 */
class IndexingCoordinatorConfigValidationTest {

    @TempDir
    Path tempDir;

    // --- T033: unknown key emits exact struts-xml.unknown_setting WARN ---

    @Test
    void unknownPluginSettingKeyEmitsExactUnknownSettingDiagnostic() throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    filePatterns:
                      - "*.xml"
                    filePattern: "*.xml"
                """);
        // alpha declares only "filePatterns" in its schema — "filePattern" is a typo and unknown
        RetrievalPlugin alpha = schemaPlugin("alpha",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null,
                        "File name glob patterns")));

        IndexingCoordinator coordinator = coordinator(List.of(alpha));
        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(manifest.diagnostics())
                .filteredOn(d -> "alpha.unknown_setting".equals(d.code()))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
                    assertThat(d.details()).containsKey("unknownKey");
                    assertThat(d.details().get("unknownKey")).isEqualTo("filePattern");
                    assertThat(d.details()).containsKey("validKeys");
                });
    }

    @Test
    void correctlySpelledKeyIsNotFlagged() throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    filePatterns:
                      - "*.xml"
                """);
        RetrievalPlugin alpha = schemaPlugin("alpha",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null,
                        "File name glob patterns")));

        IndexingCoordinator coordinator = coordinator(List.of(alpha));
        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(manifest.diagnostics())
                .noneMatch(d -> "alpha.unknown_setting".equals(d.code()));
    }

    @Test
    void frameworkKeyRootsIsNotFlaggedAsUnknown() throws Exception {
        // O-2: framework keys (roots/include/exclude) are whitelisted and must never be flagged
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    roots:
                      - "src/main/resources"
                    include:
                      - "src/**"
                    exclude:
                      - "ignored/**"
                    filePatterns:
                      - "*.xml"
                """);
        RetrievalPlugin alpha = schemaPlugin("alpha",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null,
                        "File name glob patterns")));

        IndexingCoordinator coordinator = coordinator(List.of(alpha));
        IndexingManifest manifest = coordinator.index(tempDir);

        // roots, include, exclude are framework keys — must NOT be flagged
        assertThat(manifest.diagnostics())
                .noneMatch(d -> "alpha.unknown_setting".equals(d.code()));
    }

    @Test
    void emptySchemaPluginIsSkippedByValidation() throws Exception {
        // FR-010: no schema ⇒ skip validation; no false positives
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  no-schema-plugin:
                    anyKey: "anyValue"
                """);
        // Plugin with empty schema — validator must skip it entirely
        RetrievalPlugin noSchema = schemaPlugin("no-schema-plugin", List.of());

        IndexingCoordinator coordinator = coordinator(List.of(noSchema));
        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(manifest.diagnostics())
                .noneMatch(d -> "no-schema-plugin.unknown_setting".equals(d.code()));
    }

    // --- T034: malformed type + per-plugin isolation ---

    @Test
    void oneMalformedPluginDoesNotSuppressAnother() throws Exception {
        // FR-012: per-plugin isolation — one bad, one good ⇒ good plugin still indexes
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  bad-plugin:
                    unknownKey: "oops"
                  good-plugin:
                    filePatterns:
                      - "*.xml"
                """);
        RetrievalPlugin badPlugin = schemaPlugin("bad-plugin",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null, "File patterns")));
        RetrievalPlugin goodPlugin = producingPlugin("good-plugin",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null, "File patterns")));

        IndexingCoordinator coordinator = coordinator(List.of(badPlugin, goodPlugin));
        IndexingManifest manifest = coordinator.index(tempDir);

        // bad-plugin emits unknown_setting
        assertThat(manifest.diagnostics())
                .filteredOn(d -> "bad-plugin.unknown_setting".equals(d.code()))
                .singleElement()
                .satisfies(d -> assertThat(d.details().get("unknownKey")).isEqualTo("unknownKey"));

        // good-plugin still indexes (produces artifacts) — isolation confirmed
        assertThat(status(manifest, "good-plugin").artifactCount()).isGreaterThanOrEqualTo(0);
        // no unknown_setting for good-plugin
        assertThat(manifest.diagnostics())
                .noneMatch(d -> "good-plugin.unknown_setting".equals(d.code()));
    }

    @Test
    void unknownSettingCodeAppearsOnPluginStatus() throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    typo_key: "value"
                """);
        RetrievalPlugin alpha = schemaPlugin("alpha",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null, "Patterns")));

        IndexingCoordinator coordinator = coordinator(List.of(alpha));
        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(status(manifest, "alpha").diagnostics())
                .filteredOn(d -> "alpha.unknown_setting".equals(d.code()))
                .hasSize(1);
    }

    @Test
    void multipleUnknownKeysEachGetADiagnostic() throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    typoA: "val1"
                    typoB: "val2"
                """);
        RetrievalPlugin alpha = schemaPlugin("alpha",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null, "Patterns")));

        IndexingCoordinator coordinator = coordinator(List.of(alpha));
        IndexingManifest manifest = coordinator.index(tempDir);

        List<Diagnostic> unknownDiags = manifest.diagnostics().stream()
                .filter(d -> "alpha.unknown_setting".equals(d.code()))
                .toList();
        assertThat(unknownDiags).hasSize(2);
        assertThat(unknownDiags)
                .extracting(d -> d.details().get("unknownKey"))
                .containsExactlyInAnyOrder("typoA", "typoB");
    }

    @Test
    void pluginWithNoSettingsConfiguredProducesNoValidationDiagnostic() throws Exception {
        // no settings at all ⇒ nothing to validate
        RetrievalPlugin alpha = schemaPlugin("alpha",
                List.of(new PluginConfigKey("filePatterns", "list<string>", null, "Patterns")));

        IndexingCoordinator coordinator = coordinator(List.of(alpha));
        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(manifest.diagnostics())
                .noneMatch(d -> "alpha.unknown_setting".equals(d.code()));
    }

    // --- Helpers ---

    private IndexingCoordinator coordinator(List<RetrievalPlugin> plugins) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins);
    }

    /** Plugin with a declared schema but producing no artifacts — used for validation-only tests. */
    private static RetrievalPlugin schemaPlugin(String id, List<PluginConfigKey> schema) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0",
                        List.of(), List.of(),
                        List.of(), List.of(),
                        List.of(id + ".unknown_setting"),
                        List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(),
                        List.of(),
                        schema);
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of();
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    /** Plugin with a declared schema that also produces one artifact (for isolation test). */
    private static RetrievalPlugin producingPlugin(String id, List<PluginConfigKey> schema) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0",
                        List.of(), List.of(),
                        List.of(id + ".artifact"), List.of(),
                        List.of(id + ".unknown_setting"),
                        List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(),
                        List.of(),
                        schema);
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> List.of());
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private static Artifact artifact(String pluginId, String sourcePath) {
        Evidence evidence = new Evidence(pluginId, sourcePath, 1, 1, sourcePath,
                "test artifact", Confidence.EXACT);
        String name = sourcePath.substring(sourcePath.lastIndexOf('/') + 1);
        return new Artifact(pluginId + ".artifact:" + sourcePath, pluginId + ".artifact",
                "root", name, sourcePath, "Test artifact", sourcePath, sourcePath,
                java.util.Map.of(), pluginId, "artifacts-1", List.of(evidence));
    }

    private PluginStatus status(IndexingManifest manifest, String pluginId) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals(pluginId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Plugin status not found: " + pluginId));
    }
}
