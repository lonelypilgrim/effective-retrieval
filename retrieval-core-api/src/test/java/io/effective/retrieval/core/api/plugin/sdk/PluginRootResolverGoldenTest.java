package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginRootResolverGoldenTest {

    private static final String PLUGIN_ID = "demo-plugin";

    @TempDir
    Path projectRoot;

    @Test
    void absentPluginSettingsFallsBackToDefaultsWithNoDiagnostic() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(Map.of());
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).isEmpty();
    }

    @Test
    void customRootsAreUsedAndDefaultsAreIgnored() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        Path customDir = projectRoot.resolve("custom");
        Files.createDirectories(customDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("custom"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(customDir.toAbsolutePath().normalize());
        assertThat(sink).isEmpty();
    }

    @Test
    void pathTraversalEntryRejectsTheWholeListAndEmitsOneMalformedDiagnostic() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("a", "../escape"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("demo-plugin.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("demo-plugin");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.message()).contains("../escape").contains("unsafe");
        assertThat(d.recommendedAction()).contains("project-root-relative");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        // REVIEW-4 I1: details map carries the offending entry for machine consumers.
        assertThat(d.details()).containsEntry("rejectedEntry", "../escape");
        assertThat(d.details()).containsEntry("key", "pluginSettings.demo-plugin.roots");
    }

    @Test
    void absolutePathEntryIsRejectedUnconditionally() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("/etc/passwd"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("/etc/passwd");
    }

    @Test
    void allConfiguredRootsAbsentEmitsNoRootsMatchDiagnostic() {
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("nonexistent-a", "nonexistent-b"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).isEmpty();
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("demo-plugin.no_roots_match");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("demo-plugin");
        assertThat(d.message()).contains("zero existing");
        assertThat(d.recommendedAction()).contains("existing directory");
        // REVIEW-4 I1: details() carries the configured roots list for machine consumers.
        assertThat(d.details()).containsEntry("key", "pluginSettings.demo-plugin.roots");
        assertThat(d.details()).containsKey("configuredRoots");
    }

    @Test
    void scalarPluginEntryIsTreatedAsMalformedSettings() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(Map.of(PLUGIN_ID, "default"));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("demo-plugin.malformed_settings");
        assertThat(sink.get(0).message()).contains("must be a Map").contains("String");
    }

    @Test
    void scalarRootsKeyIsTreatedAsMalformedSettings() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", "single-path")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("roots must be a List").contains("String");
    }

    @Test
    void nonStringRootsEntryIsTreatedAsMalformedSettings() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of(123))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("demo-plugin.malformed_settings");
            assertThat(diagnostic.details()).containsEntry("key", "pluginSettings.demo-plugin.roots")
                    .containsEntry("observedType", "Integer");
        });
    }

    @Test
    void duplicateConfiguredRootsAreDeduplicated() throws IOException {
        Path customDir = projectRoot.resolve("custom");
        Files.createDirectories(customDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("custom", "custom"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(customDir.toAbsolutePath().normalize());
        assertThat(sink).isEmpty();
    }

    @Test
    void nullProfileFallsBackToDefaultsWithNoDiagnostic() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                null, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).isEmpty();
    }

    @Test
    void pluginFileSelectorUsesPluginIncludeAndExclude() {
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of(
                        "include", List.of("src/main/**"),
                        "exclude", List.of("src/main/generated/**"))));
        List<Diagnostic> sink = new ArrayList<>();

        FileSelector selector = PluginRootResolver.pluginFileSelector(profile, PLUGIN_ID, sink::add);

        assertThat(selector.accepts("src/main/Foo.java")).isTrue();
        assertThat(selector.accepts("src/main/generated/Foo.java")).isFalse();
        assertThat(selector.accepts("src/test/Foo.java")).isFalse();
        assertThat(sink).isEmpty();
    }

    @Test
    void malformedPluginIncludeFallsBackToAcceptAllWithDiagnostic() {
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("include", "src/main/**")));
        List<Diagnostic> sink = new ArrayList<>();

        FileSelector selector = PluginRootResolver.pluginFileSelector(profile, PLUGIN_ID, sink::add);

        assertThat(selector.accepts("anything/under/project.txt")).isTrue();
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("demo-plugin.malformed_settings");
            assertThat(diagnostic.details()).containsEntry("key", "pluginSettings.demo-plugin.include")
                    .containsEntry("observedType", "String");
        });
    }

    @Test
    void unsafePluginExcludeFallsBackToAcceptAllWithDiagnostic() {
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("exclude", List.of("../secret/**"))));
        List<Diagnostic> sink = new ArrayList<>();

        FileSelector selector = PluginRootResolver.pluginFileSelector(profile, PLUGIN_ID, sink::add);

        assertThat(selector.accepts("src/main/Foo.java")).isTrue();
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("demo-plugin.malformed_settings");
            assertThat(diagnostic.message()).contains("../secret/**");
                    assertThat(diagnostic.details()).containsEntry("key", "pluginSettings.demo-plugin.exclude")
                    .containsEntry("rejectedEntry", "../secret/**");
        });
    }

    @Test
    void blankPluginIncludeFallsBackToAcceptAllWithDiagnostic() {
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("include", List.of("   "))));
        List<Diagnostic> sink = new ArrayList<>();

        FileSelector selector = PluginRootResolver.pluginFileSelector(profile, PLUGIN_ID, sink::add);

        assertThat(selector.accepts("outside/include.txt")).isTrue();
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("demo-plugin.malformed_settings");
            assertThat(diagnostic.message()).contains("blank");
            assertThat(diagnostic.details()).containsEntry("key", "pluginSettings.demo-plugin.include");
        });
    }

    @Test
    void blankPluginIdThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> PluginRootResolver.resolve(
                profileWithSettings(Map.of()), "", projectRoot, List.of(), d -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pluginId");
    }

    @Test
    void nullProjectRootThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> PluginRootResolver.resolve(
                profileWithSettings(Map.of()), PLUGIN_ID, null, List.of(), d -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("projectRoot");
    }

    @Test
    void traversalSegmentInMiddleOfPathIsRejected() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("subdir/../escape"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("subdir/../escape");
    }

    @Test
    void firstUnsafeEntryShortCircuitsValidationAndReportsThatEntry() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        // Two unsafe entries; the resolver short-circuits on the first.
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("../first", "../second"))));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.resolve(profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("../first");
        assertThat(sink.get(0).message()).doesNotContain("../second");
    }

    @Test
    void blankEntryInRootsListIsRejected() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("valid", "   "))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("src/main"), sink::add);

        assertThat(result).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("null or blank");
    }

    @Test
    void multipleConfiguredRootsPreservedInInputOrder() throws IOException {
        Path alpha = projectRoot.resolve("alpha");
        Path beta = projectRoot.resolve("beta");
        Path gamma = projectRoot.resolve("gamma");
        Files.createDirectories(alpha);
        Files.createDirectories(beta);
        Files.createDirectories(gamma);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("beta", "alpha", "gamma"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add);

        assertThat(result).containsExactly(
                beta.toAbsolutePath().normalize(),
                alpha.toAbsolutePath().normalize(),
                gamma.toAbsolutePath().normalize());
        assertThat(sink).isEmpty();
    }

    @Test
    void nullDiagnosticSinkDoesNotThrowOnMalformedInput() {
        // REVIEW-5 C3: emit() guard against null sink must be exercised.
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("../escape"))));

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of(), null);

        // Path-traversal entry triggers malformed_settings emission; with null
        // sink the resolver returns the defaults without throwing NPE.
        assertThat(result).isEmpty();
    }

    @Test
    void partiallyMissingRootsKeepExistingOnesWithoutDiagnostic() throws IOException {
        Path existing = projectRoot.resolve("present");
        Files.createDirectories(existing);
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("present", "absent"))));
        List<Diagnostic> sink = new ArrayList<>();

        List<Path> result = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add);

        assertThat(result).containsExactly(existing.toAbsolutePath().normalize());
        // At least one configured root resolved → no_roots_match NOT emitted.
        assertThat(sink).isEmpty();
    }

    @Test
    void sourceRootsAreUsedWhenPluginRootsAreAbsent() throws IOException {
        Path resourceRoot = projectRoot.resolve("src/main/resources");
        Files.createDirectories(resourceRoot);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of("default/resources"), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(resourceRoot.toAbsolutePath().normalize());
        assertThat(scope.roots()).hasSize(1);
        assertThat(scope.roots().getFirst().relativePath()).isEqualTo("src/main/resources");
        assertThat(scope.roots().getFirst().origin()).isEqualTo("sourceRoots");
        assertThat(scope.roots().getFirst().configuredKey()).isEqualTo(ProjectProfileRootKinds.RESOURCE_MAIN.name());
        assertThat(scope.roots().getFirst().included()).isTrue();
        // Replacing (not extending) the caller defaults is observable: one INFO per resolve.
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("demo-plugin.defaults_displaced");
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(diagnostic.details()).containsEntry("key", "sourceRoots")
                    .containsEntry("displacedDefaults", List.of("default/resources"));
        });
    }

    @Test
    void sourceRootsWithEmptyCallerDefaultsEmitNoDisplacementDiagnostic() throws IOException {
        Path resourceRoot = projectRoot.resolve("src/main/resources");
        Files.createDirectories(resourceRoot);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(resourceRoot.toAbsolutePath().normalize());
        assertThat(sink).isEmpty();
    }

    @Test
    void pluginRootsOverrideSourceRootsAndDefaults() throws IOException {
        Path pluginRoot = projectRoot.resolve("custom/templates");
        Path sourceRoot = projectRoot.resolve("src/main/resources");
        Path defaultRoot = projectRoot.resolve("default/templates");
        Files.createDirectories(pluginRoot);
        Files.createDirectories(sourceRoot);
        Files.createDirectories(defaultRoot);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("custom/templates"))),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of("default/templates"), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(pluginRoot.toAbsolutePath().normalize());
        assertThat(scope.roots()).hasSize(1);
        assertThat(scope.roots().getFirst().origin()).isEqualTo("plugin-settings");
        assertThat(scope.roots().getFirst().configuredKey()).isEqualTo("pluginSettings.demo-plugin.roots");
        assertThat(sink).isEmpty();
    }

    @Test
    void malformedPluginRootsFallBackToSourceRootsBeforeDefaults() throws IOException {
        Path sourceRoot = projectRoot.resolve("src/main/resources");
        Path defaultRoot = projectRoot.resolve("default/templates");
        Files.createDirectories(sourceRoot);
        Files.createDirectories(defaultRoot);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("../escape"))),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of("default/templates"), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(sourceRoot.toAbsolutePath().normalize());
        assertThat(scope.roots().getFirst().origin()).isEqualTo("sourceRoots");
        assertThat(sink).hasSize(2);
        assertThat(sink.getFirst().code()).isEqualTo("demo-plugin.malformed_settings");
        assertThat(sink.getFirst().details()).containsEntry("rejectedEntry", "../escape");
        assertThat(sink.get(1).code()).isEqualTo("demo-plugin.defaults_displaced");
        assertThat(sink.get(1).severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void mixedValidAndUnsafePluginRootsRejectOverrideAsWholeList() throws IOException {
        Path pluginRoot = projectRoot.resolve("custom/templates");
        Path sourceRoot = projectRoot.resolve("src/main/resources");
        Files.createDirectories(pluginRoot);
        Files.createDirectories(sourceRoot);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("custom/templates", "../escape"))),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(sourceRoot.toAbsolutePath().normalize());
        assertThat(scope.includedPaths()).doesNotContain(pluginRoot.toAbsolutePath().normalize());
        assertThat(sink).hasSize(1);
        assertThat(sink.getFirst().code()).isEqualTo("demo-plugin.malformed_settings");
    }

    @Test
    void allMissingPluginRootsProduceNoIncludedRootsAndNoRootsDiagnostic() {
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(PLUGIN_ID, Map.of("roots", List.of("missing-a", "missing-b"))),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of("default/templates"), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).isEmpty();
        assertThat(scope.roots()).extracting(PluginRootResolver.ResolvedRoot::relativePath)
                .containsExactly("missing-a", "missing-b");
        assertThat(scope.roots()).extracting(PluginRootResolver.ResolvedRoot::included)
                .containsExactly(false, false);
        assertThat(sink).hasSize(1);
        assertThat(sink.getFirst().code()).isEqualTo("demo-plugin.no_roots_match");
    }

    @Test
    void symlinkRootEscapingProjectIsRejected() throws IOException {
        Path outside = Files.createTempDirectory("plugin-root-outside");
        Path link = projectRoot.resolve("linked-root");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | IOException ex) {
            return;
        }
        ProjectProfile profile = profileWithSettings(Map.of(PLUGIN_ID, Map.of("roots", List.of("linked-root"))));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).isEmpty();
        assertThat(scope.roots()).singleElement()
                .satisfies(root -> {
                    assertThat(root.relativePath()).isEqualTo("linked-root");
                    assertThat(root.included()).isFalse();
                    assertThat(root.skipReason()).isEqualTo("unsafe_path");
                });
        assertThat(sink).singleElement()
                .satisfies(diagnostic -> {
                    assertThat(diagnostic.code()).isEqualTo("demo-plugin.unsafe_path");
                    assertThat(diagnostic.details()).containsEntry("rejectedEntry", "linked-root");
                });
    }

    @Test
    void defaultsAreUsedWhenKindsArePassedButProfileConfiguresNoSourceRoots() throws IOException {
        Path defaultDir = projectRoot.resolve("default/resources");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(Map.of(), Map.of());
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of("default/resources"), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(defaultDir.toAbsolutePath().normalize());
        assertThat(scope.roots()).singleElement().satisfies(root -> {
            assertThat(root.origin()).isEqualTo("default");
            assertThat(root.configuredKey()).isEqualTo("defaults");
            assertThat(root.included()).isTrue();
        });
        // No displacement: nothing displaced the defaults.
        assertThat(sink).isEmpty();
    }

    @Test
    void duplicateSourceRootsAreDeduplicatedWithExplicitSkipReason() throws IOException {
        Path resourceRoot = projectRoot.resolve("src/main/resources");
        Files.createDirectories(resourceRoot);
        // Two distinct spellings of the same directory: the string-level dedup upstream keeps both,
        // so the path-level dedup in the resolver has to catch them.
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(),
                        List.of("src/main/resources", "./src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(resourceRoot.toAbsolutePath().normalize());
        assertThat(scope.roots()).extracting(PluginRootResolver.ResolvedRoot::included)
                .containsExactly(true, false);
        assertThat(scope.roots().get(1).skipReason()).isEqualTo("duplicate");
        assertThat(sink).isEmpty();
    }

    @Test
    void mixedMissingAndExistingSourceRootsKeepExistingWithoutNoRootsDiagnostic() throws IOException {
        Path existing = projectRoot.resolve("src/main/resources");
        Files.createDirectories(existing);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(),
                        List.of("stale/resources", "src/main/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).containsExactly(existing.toAbsolutePath().normalize());
        assertThat(scope.roots()).extracting(PluginRootResolver.ResolvedRoot::missing)
                .containsExactly(true, false);
        assertThat(sink).isEmpty();
    }

    @Test
    void allMissingSourceRootsEmitNoRootsMatchAndDisplacementAndScanNothing() {
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("stale/resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of("default/resources"), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        // Configured-but-missing sourceRoots do NOT fall back to defaults: zero scanning, two signals.
        assertThat(scope.includedPaths()).isEmpty();
        assertThat(sink).hasSize(2);
        assertThat(sink.getFirst().code()).isEqualTo("demo-plugin.no_roots_match");
        assertThat(sink.getFirst().severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(sink.get(1).code()).isEqualTo("demo-plugin.defaults_displaced");
        assertThat(sink.get(1).severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void symlinkSourceRootEscapingProjectIsRejectedAsUnsafe() throws IOException {
        Path outside = Files.createTempDirectory("source-root-outside");
        Path link = projectRoot.resolve("linked-resources");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | IOException ex) {
            return;
        }
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("linked-resources")));
        List<Diagnostic> sink = new ArrayList<>();

        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of(), sink::add,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        assertThat(scope.includedPaths()).isEmpty();
        assertThat(scope.roots()).singleElement().satisfies(root -> {
            assertThat(root.included()).isFalse();
            assertThat(root.skipReason()).isEqualTo("unsafe_path");
            assertThat(root.origin()).isEqualTo("sourceRoots");
        });
        // unsafe_path is reported; no_roots_match is NOT (the root exists, it is just unsafe).
        assertThat(sink).extracting(Diagnostic::code)
                .containsExactly("demo-plugin.unsafe_path");
    }

    @Test
    void pluginFileSelectorRejectsBlankPluginIdAndToleratesNullProfile() {
        assertThatThrownBy(() -> PluginRootResolver.pluginFileSelector(null, " ", diagnostic -> { }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(PluginRootResolver.pluginFileSelector(null, PLUGIN_ID, diagnostic -> { })
                .accepts("any/file.txt")).isTrue();
    }

    @Test
    void excludeOnlyPluginSelectorAcceptsEverythingElse() {
        ProjectProfile profile = profileWithSettings(
                Map.of(PLUGIN_ID, Map.of("exclude", List.of("vendor/**"))));
        List<Diagnostic> sink = new ArrayList<>();

        FileSelector selector = PluginRootResolver.pluginFileSelector(profile, PLUGIN_ID, sink::add);

        assertThat(selector.accepts("src/main/App.java")).isTrue();
        assertThat(selector.accepts("vendor/lib.js")).isFalse();
        assertThat(sink).isEmpty();
    }

    @Test
    void resolveScopeRejectsNullProjectRootAndBlankPluginId() {
        assertThatThrownBy(() -> PluginRootResolver.resolveScope(
                null, PLUGIN_ID, null, List.of(), diagnostic -> { }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PluginRootResolver.resolveScope(
                null, "  ", projectRoot, List.of(), diagnostic -> { }))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void resolvedRootRecordRejectsContradictoryAndBlankArguments() {
        assertThatThrownBy(() -> new PluginRootResolver.ResolvedRoot(
                projectRoot, "src", "default", null, null, true, "missing"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("skipReason");
        assertThatThrownBy(() -> new PluginRootResolver.ResolvedRoot(
                projectRoot, " ", "default", null, null, true, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PluginRootResolver.ResolvedRoot(
                projectRoot, "src", "  ", null, null, true, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void resolveOverloadsAgreeWithResolveScopeIncludedPaths() throws IOException {
        Path resourceRoot = projectRoot.resolve("src/main/resources");
        Files.createDirectories(resourceRoot);
        ProjectProfile profile = profileWithSettingsAndSourceRoots(
                Map.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("src/main/resources")));

        List<Path> viaResolve = PluginRootResolver.resolve(
                profile, PLUGIN_ID, projectRoot, List.of("default/resources"), null,
                ProjectProfileRootKinds.RESOURCE_MAIN);
        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, PLUGIN_ID, projectRoot, List.of("default/resources"), null,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        // Both entry points are the same resolution path (and both tolerate a null sink).
        assertThat(viaResolve).isEqualTo(scope.includedPaths());
        assertThat(viaResolve).containsExactly(resourceRoot.toAbsolutePath().normalize());
    }

    private ProjectProfile profileWithSettings(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }

    private ProjectProfile profileWithSettingsAndSourceRoots(
            Map<String, Object> pluginSettings,
            Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), sourceRoots, null);
    }
}
