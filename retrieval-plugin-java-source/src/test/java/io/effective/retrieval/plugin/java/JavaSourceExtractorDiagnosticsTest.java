package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class JavaSourceExtractorDiagnosticsTest {
    @Test
    void malformedSourceEmitsParseDiagnosticAndContinuesWithValidFiles(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Good.java", """
                package com.acme;
                class Good {
                    void ok() {}
                }
                """);
        write(project, "src/main/java/com/acme/Broken.java", """
                package com.acme;
                class Broken {
                    void missingBrace() {
                """);

        JavaSourceExtractionResult result = extract(project, roots("src/main/java"));

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "java.class:com.acme.Good",
                "java.method:com.acme.Good#ok()"
        );
        Diagnostic diagnostic = onlyDiagnostic(result);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.PARSE_FAILURE);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/com/acme/Broken.java");
        assertThat(diagnostic.recommendedAction()).isEqualTo("Fix Java syntax errors or exclude this source file.");
        assertThat(diagnostic.details()).containsEntry("path", "src/main/java/com/acme/Broken.java")
                .containsEntry("legacyCode", "java.parse_failure")
                .containsKey("problems");
        assertThat(diagnostic.evidence().getFirst().sourcePath()).isEqualTo("src/main/java/com/acme/Broken.java");
        assertThat(diagnostic.evidence().getFirst().lineStart()).isNull();
        assertThat(diagnostic.evidence().getFirst().lineEnd()).isNull();
    }

    @Test
    void emptyConfiguredRootProducesNoArtifactsAndNoDiagnostics(@TempDir Path project) throws IOException {
        Files.createDirectories(project.resolve("src/main/java"));

        JavaSourceExtractionResult result = extract(project, roots("src/main/java"));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void noJavaFilesInConfiguredRootAreIgnoredWithoutNoise(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/config.xml", "<beans />");
        write(project, "src/main/java/com/acme/README.md", "# docs");
        write(project, "src/main/java/com/acme/Compiled.class", "not actually bytecode");

        JavaSourceExtractionResult result = extract(project, roots("src/main/java"));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void generatedTargetFilesUnderSourceRootAreExcluded(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Real.java", "package com.acme;\nclass Real {}\n");
        write(project, "src/main/java/target/generated/Generated.java", "package generated;\nclass Generated {}\n");

        JavaSourceExtractionResult result = extract(project, roots("src/main/java"));

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("java.class:com.acme.Real");
        assertThat(result.artifacts()).extracting(Artifact::id)
                .doesNotContain("java.class:generated.Generated");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void defaultExtractionUsesFallbackRootAndReportsFallbackDiagnostic(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Fallback.java", "package com.acme;\nclass Fallback {}\n");

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("java.class:com.acme.Fallback");
        Diagnostic diagnostic = onlyDiagnostic(result);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java");
        assertThat(diagnostic.details()).containsEntry("rootKind", "java.source");
        assertThat(diagnostic.details()).containsEntry("legacyCode", "java.source_root_fallback");
    }

    @Test
    void missingConfiguredRootDoesNotPreventValidRootExtraction(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Present.java", "package com.acme;\nclass Present {}\n");
        ProjectProfile profile = profile(project, Map.of("java", List.of("missing/java", "src/main/java")));

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("java.class:com.acme.Present");
        Diagnostic diagnostic = onlyDiagnostic(result);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);
        assertThat(diagnostic.sourceLocation()).isEqualTo("missing/java");
        assertThat(diagnostic.message()).isEqualTo("Configured Java source root does not exist: missing/java");
        assertThat(diagnostic.details()).containsEntry("path", "missing/java")
                .containsEntry("rootKind", "java.source")
                .containsEntry("configuredKey", "java")
                .containsEntry("legacyCode", "java.source_root_missing");
    }

    @Test
    void extractionMethodReturningArtifactsOnlyPreservesCompatibility(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Compat.java", """
                package com.acme;
                class Compat {
                    String id;
                }
                """);

        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(project);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "java.class:com.acme.Compat",
                "java.field:com.acme.Compat#id"
        );
    }

    @Test
    void extractorDoesNotThrowWhenFallbackRootIsAbsent(@TempDir Path project) {
        assertThatCode(() -> new JavaSourceArtifactExtractor().extractWithDiagnostics(project))
                .doesNotThrowAnyException();

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor().extractWithDiagnostics(project);
        assertThat(result.artifacts()).isEmpty();
        Diagnostic diagnostic = onlyDiagnostic(result);
        assertThat(diagnostic.code()).isEqualTo(JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java");
        assertThat(diagnostic.details()).containsEntry("rootKind", "java.source");
        assertThat(diagnostic.details()).containsEntry("legacyCode", "java.source_root_fallback");
    }

    private JavaSourceExtractionResult extract(Path project, Map<String, List<String>> sourceRoots) {
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile(project, sourceRoots));
    }

    private Map<String, List<String>> roots(String javaRoot) {
        return Map.of("java", List.of(javaRoot));
    }

    private ProjectProfile profile(Path project, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), sourceRoots, "hash");
    }

    private void write(Path project, String relativePath, String content) throws IOException {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Diagnostic onlyDiagnostic(JavaSourceExtractionResult result) {
        assertThat(result.diagnostics()).hasSize(1);
        return result.diagnostics().getFirst();
    }
}
