package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaDeclarationArtifactFactoryTest {
    @Test
    void declarationWithoutParserRangeEmitsReducedEvidenceDiagnostic(@TempDir Path project) {
        ClassOrInterfaceDeclaration synthetic = new ClassOrInterfaceDeclaration();
        synthetic.setName("Synthetic");
        JavaSourceRootResolver.JavaSourceRoot root =
                new JavaSourceRootResolver.JavaSourceRoot(project.resolve("src/main/java"), "src/main/java", "root",
                        false, "java.source");
        List<Diagnostic> diagnostics = new ArrayList<>();
        JavaDeclarationArtifactFactory factory = new JavaDeclarationArtifactFactory(
                project,
                root,
                project.resolve("src/main/java/com/acme/Synthetic.java"),
                "com.acme",
                List.of(),
                diagnostics
        );

        List<Artifact> artifacts = factory.artifacts(synthetic);

        assertThat(artifacts).extracting(Artifact::id).containsExactly("java.class:com.acme.Synthetic");
        assertThat(artifacts.getFirst().evidence()).hasSize(1);
        assertThat(artifacts.getFirst().evidence().getFirst().lineStart()).isNull();
        assertThat(artifacts.getFirst().evidence().getFirst().lineEnd()).isNull();
        assertThat(artifacts.getFirst().evidence().getFirst().confidence().name()).isEqualTo("HEURISTIC");
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.getFirst().code()).isEqualTo(JavaExtractionDiagnosticCodes.REDUCED_EVIDENCE_PRECISION);
        assertThat(diagnostics.getFirst().severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(diagnostics.getFirst().sourceLocation()).isEqualTo("src/main/java/com/acme/Synthetic.java");
        assertThat(diagnostics.getFirst().recommendedAction())
                .isEqualTo("Use the file path and nearest enclosing declaration for navigation.");
        assertThat(diagnostics.getFirst().details()).containsEntry("artifact", "Java class com.acme.Synthetic");
        assertThat(diagnostics.getFirst().details()).doesNotContainKey("legacyCode");
    }
}
