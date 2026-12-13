package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class IndexingCoordinatorProfileLoadTest {

    @TempDir
    Path tempDir;

    private Path fixture(String name) {
        try {
            return Path.of(Objects.requireNonNull(
                    getClass().getResource("/fixtures/profile/" + name)).toURI());
        } catch (java.net.URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void indexingCoordinatorInjectsLoadedSettingsIntoProfile() throws Exception {
        Files.copy(fixture("valid-settings.yml"), tempDir.resolve("retrieval-profile.yml"));
        AtomicReference<ProjectProfile> capturedProfile = new AtomicReference<>();
        IndexingCoordinator coordinator = coordinator(List.of(recordingPlugin("test", capturedProfile)));

        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(capturedProfile.get()).isNotNull();
        assertThat(capturedProfile.get().pluginSettings()).containsKey("sql-schema");
        assertThat(manifest.diagnostics())
                .filteredOn(d -> "profile.settings_loaded".equals(d.code()))
                .hasSize(1)
                .first()
                .satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
                    assertThat(d.producer()).isEqualTo("retrieval-core-runtime");
                    assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
                });
    }

    @Test
    void indexingCoordinatorUsesEmptySettingsWhenFileAbsent() {
        AtomicReference<ProjectProfile> capturedProfile = new AtomicReference<>();
        IndexingCoordinator coordinator = coordinator(List.of(recordingPlugin("test", capturedProfile)));

        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(capturedProfile.get()).isNotNull();
        assertThat(capturedProfile.get().pluginSettings()).isEmpty();
        assertThat(manifest.diagnostics())
                .noneMatch(d -> d.code().startsWith("profile.settings_"));
    }

    @Test
    void indexingCoordinatorContinuesAfterMalformedYaml() throws Exception {
        Files.copy(fixture("invalid-yaml.yml"), tempDir.resolve("retrieval-profile.yml"));
        AtomicReference<ProjectProfile> capturedProfile = new AtomicReference<>();
        IndexingCoordinator coordinator = coordinator(List.of(recordingPlugin("test", capturedProfile)));

        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(manifest).isNotNull();
        assertThat(manifest.generationId()).isNotBlank();
        assertThat(capturedProfile.get()).isNotNull();
        assertThat(capturedProfile.get().pluginSettings()).isEmpty();
        assertThat(manifest.diagnostics())
                .filteredOn(d -> "profile.settings_malformed".equals(d.code()))
                .hasSize(1)
                .first()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
    }

    @Test
    void pluginScopedExcludeOnlyAffectsThatPluginAndEmitsAggregateDiagnostic() throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    exclude:
                      - ignored/**
                """);
        List<String> candidatePaths = List.of("src/main/shared.txt", "ignored/shared.txt");
        IndexingCoordinator coordinator = coordinator(List.of(
                pathSelectingPlugin("alpha", candidatePaths),
                pathSelectingPlugin("beta", candidatePaths)));

        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(status(manifest, "alpha").artifactCount()).isEqualTo(1);
        assertThat(status(manifest, "beta").artifactCount()).isEqualTo(2);
        assertThat(manifest.diagnostics())
                .filteredOn(d -> "profile.plugin_files_excluded".equals(d.code()))
                .singleElement()
                .satisfies(d -> assertThat(d.details())
                        .containsEntry("pluginId", "alpha")
                        .containsEntry("excludedFileCount", 1L));
        assertThat(status(manifest, "alpha").diagnostics())
                .filteredOn(d -> "profile.plugin_files_excluded".equals(d.code()))
                .hasSize(1);
        assertThat(status(manifest, "beta").diagnostics())
                .noneMatch(d -> "profile.plugin_files_excluded".equals(d.code()));
    }

    @Test
    void malformedPluginSelectorFallsBackToAcceptAllAndKeepsIndexingAlive() throws Exception {
        // include must be a list; a scalar is malformed and must not suppress the plugin's files.
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    include: src/**
                """);
        List<String> candidatePaths = List.of("src/main/shared.txt", "ignored/shared.txt");
        IndexingCoordinator coordinator = coordinator(List.of(
                pathSelectingPlugin("alpha", candidatePaths),
                pathSelectingPlugin("beta", candidatePaths)));

        IndexingManifest manifest = coordinator.index(tempDir);

        // Fail-open: alpha still indexes everything, the misconfiguration is reported on its status.
        assertThat(status(manifest, "alpha").artifactCount()).isEqualTo(2);
        assertThat(status(manifest, "beta").artifactCount()).isEqualTo(2);
        assertThat(status(manifest, "alpha").diagnostics())
                .filteredOn(d -> "alpha.malformed_settings".equals(d.code()))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
        assertThat(status(manifest, "beta").diagnostics())
                .noneMatch(d -> d.code().endsWith("malformed_settings"));
        assertThat(manifest.diagnostics())
                .noneMatch(d -> "profile.plugin_files_excluded".equals(d.code()));
    }

    @Test
    void linkExtractionContextsAlsoApplyPluginSelectorsAndFeedTheAggregate() throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  gamma:
                    exclude:
                      - ignored/**
                """);
        List<String> candidatePaths = List.of("src/main/shared.txt", "ignored/shared.txt");
        IndexingCoordinator coordinator = coordinator(List.of(
                linkSelectingPlugin("gamma", candidatePaths)));

        IndexingManifest manifest = coordinator.index(tempDir);

        // The plugin-scoped exclusion observed by the LINK context surfaces in the same aggregate.
        assertThat(manifest.diagnostics())
                .filteredOn(d -> "profile.plugin_files_excluded".equals(d.code()))
                .singleElement()
                .satisfies(d -> assertThat(d.details())
                        .containsEntry("pluginId", "gamma")
                        .containsEntry("excludedFileCount", 1L));
    }

    @Test
    void matchedFileSymlinkEscapeIsRejectedBeforeRead() throws Exception {
        Path outside = Files.createTempDirectory(tempDir.getParent(), "outside-secret-");
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(tempDir.resolve("linked-secret.txt"), outside.resolve("secret.txt"));
        IndexingCoordinator coordinator = coordinator(List.of(pathSafePlugin("alpha", List.of("linked-secret.txt"))));

        IndexingManifest manifest = coordinator.index(tempDir);

        assertThat(status(manifest, "alpha").artifactCount()).isZero();
        assertThat(manifest.diagnostics())
                .filteredOn(d -> "alpha.unsafe_path".equals(d.code()))
                .singleElement()
                .satisfies(d -> assertThat(d.details())
                        .containsEntry("path", "linked-secret.txt")
                        .containsEntry("reason", "matched_file_escapes_project_root"));
    }

    @Test
    void broadToNarrowReindexRemovesArtifactsExcludedByUpdatedPluginSelector() throws Exception {
        List<String> candidatePaths = List.of("src/main/shared.txt", "ignored/shared.txt");
        IndexingCoordinator coordinator = coordinator(List.of(pathSelectingPlugin("alpha", candidatePaths)));

        IndexingManifest broad = coordinator.index(tempDir);
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    exclude:
                      - ignored/**
                """);
        IndexingManifest narrow = coordinator.index(tempDir);

        assertThat(broad.artifactCount()).isEqualTo(2);
        assertThat(narrow.artifactCount()).isEqualTo(1);
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(tempDir)).artifacts())
                .extracting(Artifact::id)
                .containsExactly("alpha.file:src/main/shared.txt");
    }

    @Test
    void narrowToBroadReindexRestoresArtifactsAfterPluginSelectorIsRemoved() throws Exception {
        // Inverse of the broad→narrow case: deleting the exclusion must bring the file back.
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  alpha:
                    exclude:
                      - ignored/**
                """);
        List<String> candidatePaths = List.of("src/main/shared.txt", "ignored/shared.txt");
        IndexingCoordinator coordinator = coordinator(List.of(pathSelectingPlugin("alpha", candidatePaths)));

        IndexingManifest narrow = coordinator.index(tempDir);
        Files.deleteIfExists(tempDir.resolve("retrieval-profile.yml"));
        IndexingManifest broad = coordinator.index(tempDir);

        assertThat(narrow.artifactCount()).isEqualTo(1);
        assertThat(broad.artifactCount()).isEqualTo(2);
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(tempDir)).artifacts())
                .extracting(Artifact::id)
                .containsExactlyInAnyOrder("alpha.file:src/main/shared.txt", "alpha.file:ignored/shared.txt");
    }

    private IndexingCoordinator coordinator(List<RetrievalPlugin> plugins) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins);
    }

    private RetrievalPlugin recordingPlugin(String id, AtomicReference<ProjectProfile> capturedProfile) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> {
                    capturedProfile.set(context.projectProfile());
                    return List.of();
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private RetrievalPlugin pathSelectingPlugin(String id, List<String> candidatePaths) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(id + ".file"),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> candidatePaths.stream()
                        .filter(context::accepts)
                        .map(path -> artifact(id, path, context.projectProfile().profileHash()))
                        .toList());
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private RetrievalPlugin pathSafePlugin(String id, List<String> candidatePaths) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(id + ".file"),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> candidatePaths.stream()
                        .filter(path -> context.accepts(projectRoot, projectRoot.resolve(path)))
                        .map(path -> artifact(id, path, context.projectProfile().profileHash()))
                        .toList());
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private RetrievalPlugin linkSelectingPlugin(String id, List<String> candidatePaths) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(),
                        List.of(id + ".links"), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of();
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> {
                    candidatePaths.stream().filter(context::accepts).forEach(path -> { });
                    return List.of();
                });
            }
        };
    }

    private Artifact artifact(String pluginId, String sourcePath, String generationId) {
        Evidence evidence = new Evidence(pluginId, sourcePath, 1, 1, sourcePath,
                "test artifact", Confidence.EXACT);
        String name = sourcePath.substring(sourcePath.lastIndexOf('/') + 1);
        return new Artifact(pluginId + ".file:" + sourcePath, pluginId + ".file", "root", name, sourcePath,
                "Selected file " + sourcePath, sourcePath, sourcePath, java.util.Map.of(), pluginId,
                generationId, List.of(evidence));
    }

    private PluginStatus status(IndexingManifest manifest, String pluginId) {
        return manifest.pluginStatuses().stream()
                .filter(status -> status.pluginId().equals(pluginId))
                .findFirst()
                .orElseThrow();
    }
}
