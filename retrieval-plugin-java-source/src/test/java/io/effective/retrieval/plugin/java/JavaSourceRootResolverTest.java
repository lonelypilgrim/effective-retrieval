package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaSourceRootResolverTest {
    private final JavaSourceRootResolver resolver = new JavaSourceRootResolver();

    @Test
    void configuredJavaAndTestRootsPreserveOrderDeduplicateAndClassifyTestScope(@TempDir Path project) throws IOException {
        mkdir(project, "module-a/src/main/java");
        mkdir(project, "module-a/src/test/java");
        mkdir(project, "module-b/custom-java");
        ProjectProfile profile = profile(project, Map.of(
                ProjectProfileRootKinds.JAVA_SOURCE.name(), List.of("module-a/src/main/java", "module-b/custom-java"),
                "java", List.of("module-a/src/main/java"),
                ProjectProfileRootKinds.JAVA_TEST.name(), List.of("module-a/src/test/java")
        ));

        JavaSourceRootResolver.JavaSourceRootResolution resolution = resolver.resolve(project, profile);

        assertThat(resolution.diagnostics()).isEmpty();
        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::relativePath)
                .containsExactly("module-a/src/main/java", "module-b/custom-java", "module-a/src/test/java");
        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::module)
                .containsExactly("module-a", "root", "module-a");
        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::testScope)
                .containsExactly(false, false, true);
        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::rootKind)
                .containsExactly("java.source", "java.source", "java.test");
    }

    @Test
    void fallbackRootEmitsWarningAndUsesSrcMainJavaOnlyWhenNoRootsConfigured(@TempDir Path project) throws IOException {
        mkdir(project, "src/main/java");
        ProjectProfile profile = profile(project, Map.of());

        JavaSourceRootResolver.JavaSourceRootResolution resolution = resolver.resolve(project, profile);

        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::relativePath)
                .containsExactly("src/main/java");
        Diagnostic diagnostic = onlyDiagnostic(resolution);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java");
        assertThat(diagnostic.recommendedAction()).isEqualTo("Configure projectProfile.sourceRoots.java to avoid fallback.");
        assertThat(diagnostic.details()).containsEntry("path", "src/main/java");
        assertThat(diagnostic.details()).containsEntry("rootKind", "java.source");
        assertThat(diagnostic.details()).containsEntry("legacyCode", "java.source_root_fallback");
        assertThat(diagnostic.evidence()).hasSize(1);
        assertThat(diagnostic.evidence().getFirst().sourcePath()).isEqualTo("src/main/java");
        assertThat(diagnostic.evidence().getFirst().lineStart()).isNull();
        assertThat(diagnostic.evidence().getFirst().lineEnd()).isNull();
    }

    @Test
    void fallbackWarningIsStillReportedWhenDefaultRootDoesNotExist(@TempDir Path project) {
        ProjectProfile profile = profile(project, Map.of());

        JavaSourceRootResolver.JavaSourceRootResolution resolution = resolver.resolve(project, profile);

        assertThat(resolution.roots()).isEmpty();
        Diagnostic diagnostic = onlyDiagnostic(resolution);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java");
        assertThat(diagnostic.message()).isEqualTo("No Java source roots configured; using src/main/java fallback.");
        assertThat(diagnostic.details()).containsEntry("legacyCode", "java.source_root_fallback");
    }

    @Test
    void missingConfiguredRootEmitsWarningWithoutDroppingValidRoot(@TempDir Path project) throws IOException {
        mkdir(project, "src/main/java");
        ProjectProfile profile = profile(project, Map.of(
                "java", List.of("missing/src/main/java", "src/main/java")
        ));

        JavaSourceRootResolver.JavaSourceRootResolution resolution = resolver.resolve(project, profile);

        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::relativePath)
                .containsExactly("src/main/java");
        Diagnostic diagnostic = onlyDiagnostic(resolution);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.sourceLocation()).isEqualTo("missing/src/main/java");
        assertThat(diagnostic.message()).isEqualTo("Configured Java source root does not exist: missing/src/main/java");
        assertThat(diagnostic.recommendedAction()).isEqualTo("Remove the missing root or create it.");
        assertThat(diagnostic.details()).containsEntry("rootKind", "java.source")
                .containsEntry("configuredKey", "java")
                .containsEntry("legacyCode", "java.source_root_missing");
    }

    @Test
    void rootEscapingProjectIsRejectedWithRelativeRootGuidance(@TempDir Path project) throws IOException {
        mkdir(project, "src/main/java");
        ProjectProfile profile = profile(project, Map.of(
                "java", List.of("../outside", "src/main/java")
        ));

        JavaSourceRootResolver.JavaSourceRootResolution resolution = resolver.resolve(project, profile);

        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::relativePath)
                .containsExactly("src/main/java");
        Diagnostic diagnostic = onlyDiagnostic(resolution);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);
        assertThat(diagnostic.message()).isEqualTo("Configured Java source root escapes project root: ../outside");
        assertThat(diagnostic.recommendedAction()).isEqualTo("Use project-relative Java source roots.");
        assertThat(diagnostic.sourceLocation()).isEqualTo(project.resolve("../outside").normalize().toString());
        assertThat(diagnostic.details()).containsEntry("rootKind", "java.source")
                .containsEntry("configuredKey", "java")
                .containsEntry("legacyCode", "java.source_root_missing");
    }

    @Test
    void generatedSourceRootIsOptInAndClassifiedExplicitly(@TempDir Path project) throws IOException {
        mkdir(project, "target/generated-sources/annotations");
        ProjectProfile profile = profile(project, Map.of(
                ProjectProfileRootKinds.GENERATED_SOURCE.name(), List.of("target/generated-sources/annotations")
        ));

        JavaSourceRootResolver.JavaSourceRootResolution resolution = resolver.resolve(project, profile);

        assertThat(resolution.diagnostics()).isEmpty();
        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::relativePath)
                .containsExactly("target/generated-sources/annotations");
        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::rootKind)
                .containsExactly("generated.source");
    }

    @Test
    void existingEmptyConfiguredRootProducesNoDiagnostics(@TempDir Path project) throws IOException {
        mkdir(project, "empty/src/main/java");
        ProjectProfile profile = profile(project, Map.of("java", List.of("empty/src/main/java")));

        JavaSourceRootResolver.JavaSourceRootResolution resolution = resolver.resolve(project, profile);

        assertThat(resolution.diagnostics()).isEmpty();
        assertThat(resolution.roots()).extracting(JavaSourceRootResolver.JavaSourceRoot::relativePath)
                .containsExactly("empty/src/main/java");
    }

    @Test
    void generatedPathDetectionOnlyMatchesTargetPathSegment() {
        assertThat(resolver.isGeneratedPath(Path.of("target", "generated-sources", "Example.java"))).isTrue();
        assertThat(resolver.isGeneratedPath(Path.of("com", "acme", "target", "Example.java"))).isTrue();
        assertThat(resolver.isGeneratedPath(Path.of("com", "acme", "targeted", "Example.java"))).isFalse();
        assertThat(resolver.isGeneratedPath(Path.of("com", "acme", "Target.java"))).isFalse();
    }

    @Test
    void relativizeReturnsProjectRelativePathsAndLeavesExternalPathsAbsolute(@TempDir Path project) {
        Path inside = project.resolve("src/main/java/com/acme/App.java");
        Path outside = project.getParent().resolve("outside/App.java");

        assertThat(JavaSourceRootResolver.relativize(project, inside)).isEqualTo("src/main/java/com/acme/App.java");
        assertThat(JavaSourceRootResolver.relativize(project, outside)).isEqualTo(outside.toString());
    }

    private Diagnostic onlyDiagnostic(JavaSourceRootResolver.JavaSourceRootResolution resolution) {
        assertThat(resolution.diagnostics()).hasSize(1);
        return resolution.diagnostics().getFirst();
    }

    private void mkdir(Path project, String relativePath) throws IOException {
        Files.createDirectories(project.resolve(relativePath));
    }

    private ProjectProfile profile(Path project, Map<String, List<String>> roots) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), roots, "hash");
    }
}
