package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 098 — ExtractionContext carries the file selector and counts exclusions (FR-008). */
class ExtractionContextFileSelectorTest {

    private ExtractionContext context() {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        return new ExtractionContext(profile, query -> null);
    }

    @Test
    void defaultSelectorAcceptsEverythingAndCountsNothing() {
        ExtractionContext context = context();

        assertThat(context.fileSelector()).isSameAs(FileSelector.acceptAll());
        assertThat(context.accepts("src/main/java/Foo.java")).isTrue();
        assertThat(context.accepts("anything/generated/Bar.java")).isTrue();
        assertThat(context.excludedFileCount()).isZero();
    }

    @Test
    void acceptsConsultsInstalledSelectorAndCountsExclusions() {
        ExtractionContext context = context();
        context.setFileSelector(FileSelector.of(List.of(), List.of("**/generated/**")));

        assertThat(context.accepts("src/main/java/Foo.java")).isTrue();
        assertThat(context.accepts("src/generated/Foo.java")).isFalse();
        assertThat(context.accepts("mod/generated/Bar.java")).isFalse();

        // Two rejections counted; the accepted file is not counted.
        assertThat(context.excludedFileCount()).isEqualTo(2);
    }

    @Test
    void nullSelectorResetsToAcceptAll() {
        ExtractionContext context = context();
        context.setFileSelector(FileSelector.of(List.of(), List.of("*.java")));
        assertThat(context.accepts("Foo.java")).isFalse();

        context.setFileSelector(null);
        assertThat(context.fileSelector()).isSameAs(FileSelector.acceptAll());
        assertThat(context.accepts("Foo.java")).isTrue();
    }

    @Test
    void secretSkipAppliesFirstAndIsNotCountedAndOverridesInclude() {
        ExtractionContext context = context();
        // User include would match the secret file, but the secret-skip base wins (FR-003b).
        context.setFileSelector(FileSelector.of(List.of("**/*.properties"), List.of()));
        context.setSecretSkip(path -> path.contains("secret"));

        assertThat(context.accepts("src/main/resources/application-secret.properties")).isFalse();
        assertThat(context.accepts("src/main/resources/application.properties")).isTrue();
        // The secret rejection is NOT counted toward profile.files_excluded.
        assertThat(context.excludedFileCount()).isZero();
    }

    @Test
    void nullSecretSkipResetsToNothingSecret() {
        ExtractionContext context = context();
        context.setSecretSkip(path -> true);
        assertThat(context.accepts("anything")).isFalse();

        context.setSecretSkip(null);
        assertThat(context.accepts("anything")).isTrue();
    }

    @Test
    void linkContextInheritsFileSelection() {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        LinkContext context = new LinkContext(profile, query -> null, List.of(), null);
        context.setFileSelector(FileSelector.of(List.of(), List.of("**/generated/**")));

        assertThat(context.accepts("src/main/java/Foo.java")).isTrue();
        assertThat(context.accepts("src/generated/Foo.java")).isFalse();
        assertThat(context.excludedFileCount()).isEqualTo(1);
    }

    @Test
    void pluginSelectorRejectionIsCountedSeparatelyFromGlobalSelection() {
        ExtractionContext context = context();
        context.setFileSelector(FileSelector.of(List.of("src/**"), List.of()));
        context.setPluginFileSelector(FileSelector.of(List.of(), List.of("src/noisy/**")));

        assertThat(context.accepts("src/main/Foo.java")).isTrue();
        assertThat(context.accepts("src/noisy/Foo.java")).isFalse();
        assertThat(context.accepts("other/Foo.java")).isFalse();

        assertThat(context.excludedFileCount()).isEqualTo(1);
        assertThat(context.pluginExcludedFileCount()).isEqualTo(1);
    }

    @Test
    void pluginIncludeCannotResurrectGlobalExclude() {
        ExtractionContext context = context();
        context.setFileSelector(FileSelector.of(List.of(), List.of("src/generated/**")));
        context.setPluginFileSelector(FileSelector.of(List.of("src/generated/**"), List.of()));

        assertThat(context.accepts("src/generated/Foo.java")).isFalse();

        assertThat(context.excludedFileCount()).isEqualTo(1);
        assertThat(context.pluginExcludedFileCount()).isZero();
    }

    @Test
    void unresolvableMatchedFileIsRejectedWithDiagnosticInsteadOfSilently(@TempDir Path projectRoot)
            throws IOException {
        ExtractionContext context = context();
        context.setPluginId("demo");
        Path broken = projectRoot.resolve("dangling.properties");
        try {
            Files.createSymbolicLink(broken, projectRoot.resolve("missing-target.properties"));
        } catch (UnsupportedOperationException | IOException ex) {
            return; // platform without symlink support: nothing to verify
        }

        assertThat(context.accepts(projectRoot, broken)).isFalse();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("demo.unsafe_path");
            assertThat(diagnostic.details()).containsEntry("reason", "matched_file_unresolvable")
                    .containsEntry("path", "dangling.properties");
        });
    }

    @Test
    void existingFileUnderProjectRootIsAcceptedViaPathAwareOverloadRepeatedly(@TempDir Path projectRoot)
            throws IOException {
        // Also exercises the cached project-root realpath across consecutive calls.
        ExtractionContext context = context();
        Path file = projectRoot.resolve("src/app.properties");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "k=v\n");

        assertThat(context.accepts(projectRoot, file)).isTrue();
        assertThat(context.accepts(projectRoot, file)).isTrue();
        assertThat(context.diagnostics()).isEmpty();
        assertThat(context.excludedFileCount()).isZero();
    }

    @Test
    void effectiveFileSelectorComposesGlobalAndPluginSelection() {
        ExtractionContext context = context();
        context.setFileSelector(FileSelector.of(List.of("src/**"), List.of()));
        context.setPluginFileSelector(FileSelector.of(List.of(), List.of("src/noisy/**")));

        FileSelector effective = context.effectiveFileSelector();

        assertThat(effective.accepts("src/main/Foo.java")).isTrue();
        assertThat(effective.accepts("src/noisy/Foo.java")).isFalse();
        assertThat(effective.accepts("other/Foo.java")).isFalse();
        // Composition is a pure view: consulting it does not bump the context counters.
        assertThat(context.excludedFileCount()).isZero();
        assertThat(context.pluginExcludedFileCount()).isZero();
    }

    @Test
    void pathAwareOverloadRejectsNullArgumentsWithoutDiagnostics(@TempDir Path projectRoot) {
        ExtractionContext context = context();

        assertThat(context.accepts(null, projectRoot.resolve("a.txt"))).isFalse();
        assertThat(context.accepts(projectRoot, null)).isFalse();
        assertThat(context.accepts((Path) null, null)).isFalse();
        assertThat(context.diagnostics()).isEmpty();
        assertThat(context.excludedFileCount()).isZero();
    }

    @Test
    void secretSkipAppliesThroughPathAwareOverloadWithoutCounting(@TempDir Path projectRoot)
            throws IOException {
        ExtractionContext context = context();
        context.setSecretSkip(path -> path.contains("secret"));
        Path file = projectRoot.resolve("conf/app-secret.properties");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "k=v\n");

        assertThat(context.accepts(projectRoot, file)).isFalse();
        // Secret rejection is neither counted nor reported as unsafe.
        assertThat(context.excludedFileCount()).isZero();
        assertThat(context.pluginExcludedFileCount()).isZero();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void pluginSelectorRejectionCountsThroughPathAwareOverload(@TempDir Path projectRoot)
            throws IOException {
        ExtractionContext context = context();
        context.setPluginFileSelector(FileSelector.of(List.of(), List.of("ignored/**")));
        Path ignored = projectRoot.resolve("ignored/file.txt");
        Path kept = projectRoot.resolve("src/file.txt");
        Files.createDirectories(ignored.getParent());
        Files.createDirectories(kept.getParent());
        Files.writeString(ignored, "x");
        Files.writeString(kept, "x");

        assertThat(context.accepts(projectRoot, ignored)).isFalse();
        assertThat(context.accepts(projectRoot, kept)).isTrue();
        assertThat(context.pluginExcludedFileCount()).isEqualTo(1);
        assertThat(context.excludedFileCount()).isZero();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void blankPluginIdDoesNotOverrideDefaultDiagnosticNamespace(@TempDir Path projectRoot)
            throws IOException {
        ExtractionContext context = context();
        context.setPluginId("  ");
        Path broken = projectRoot.resolve("dangling.txt");
        try {
            Files.createSymbolicLink(broken, projectRoot.resolve("missing.txt"));
        } catch (UnsupportedOperationException | IOException ex) {
            return;
        }

        assertThat(context.accepts(projectRoot, broken)).isFalse();
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic ->
                assertThat(diagnostic.code()).isEqualTo("plugin.unsafe_path"));
    }
}
