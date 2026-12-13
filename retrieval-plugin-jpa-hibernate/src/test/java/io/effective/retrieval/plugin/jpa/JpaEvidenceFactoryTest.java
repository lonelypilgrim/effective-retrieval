package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JpaEvidenceFactoryTest {
    @Test
    void exactEvidenceUsesProjectRelativePathAndOneBasedLineRange() {
        CompilationUnit unit = StaticJavaParser.parse("""
                package com.acme.orders;

                @Entity
                class OrderEntity {
                }
                """);
        ClassOrInterfaceDeclaration type = unit.findFirst(ClassOrInterfaceDeclaration.class).orElseThrow();
        Path project = Path.of("/workspace/project");
        Path file = project.resolve("src/main/java/com/acme/orders/OrderEntity.java");

        Evidence evidence = JpaEvidenceFactory.exact(project, file, type, "JPA entity OrderEntity",
                "Direct JPA entity annotation", Confidence.EXACT);

        assertThat(evidence.producer()).isEqualTo("jpa-hibernate");
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/orders/OrderEntity.java");
        assertThat(evidence.lineStart()).isEqualTo(3);
        assertThat(evidence.lineEnd()).isEqualTo(5);
        assertThat(evidence.snippet()).isEqualTo("JPA entity OrderEntity");
        assertThat(evidence.reason()).isEqualTo("Direct JPA entity annotation");
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        // Feature 338: both endpoints came from the parser's own range, so they bound the fact.
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
    }

    /**
     * Feature 338 (FR-003/FR-006): {@code exact()}'s no-parser-range fallback already ANNOUNCES reduced
     * precision in its reason text. A producer that has said that must not then claim an exact locality,
     * so the declared precision has to be exactly {@code FILE_LEVEL} — the path and nothing finer.
     *
     * <p>The assertion is exact-member, not {@code isNotNull()}: "some precision was declared" would pass
     * against {@code EXACT_RANGE} and would therefore not detect the contradiction it exists to forbid.
     * The paired {@code EXACT_RANGE} assertion on the ranged path above is what makes this cell
     * non-vacuous — a factory that hardcoded {@code FILE_LEVEL} everywhere would fail that one.
     */
    @Test
    void reducedParserRangeFallbackDeclaresFileLevelPrecisionNotAnExactLocality() {
        // A programmatically constructed node carries no Range, which is exactly the condition the
        // fallback branch tests (range.isEmpty()).
        ClassOrInterfaceDeclaration rangeless = new ClassOrInterfaceDeclaration();
        assertThat(rangeless.getRange()).isEmpty();
        Path project = Path.of("/workspace/project");
        Path file = project.resolve("src/main/java/com/acme/orders/OrderEntity.java");

        Evidence evidence = JpaEvidenceFactory.exact(project, file, rangeless, "JPA entity OrderEntity",
                "Direct JPA entity annotation", Confidence.EXACT);

        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        // Pin that this really is the reduced-precision branch and not the ranged one.
        assertThat(evidence.reason()).isEqualTo("Direct JPA entity annotation with reduced parser range precision");
        assertThat(evidence.lineStart()).isNull();
        assertThat(evidence.lineEnd()).isNull();
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/orders/OrderEntity.java");
    }

    @Test
    void diagnosticEvidenceUsesHeuristicConfidenceAndStableReason() {
        Path project = Path.of("/workspace/project");
        Path file = project.resolve("src/main/java/com/acme/orders/Broken.java");

        Evidence evidence = JpaEvidenceFactory.diagnosticEvidence(project, file,
                JpaExtractionDiagnosticCodes.PARSE_FAILED, "Unable to parse Java source file");

        assertThat(evidence.producer()).isEqualTo("jpa-hibernate");
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/orders/Broken.java");
        assertThat(evidence.lineStart()).isNull();
        assertThat(evidence.lineEnd()).isNull();
        assertThat(evidence.snippet()).isEqualTo(JpaExtractionDiagnosticCodes.PARSE_FAILED);
        assertThat(evidence.reason()).isEqualTo("Unable to parse Java source file");
        assertThat(evidence.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void diagnosticBuildsFallbackEvidenceWhenNoneProvided() {
        Path project = Path.of("/workspace/project");
        Path file = project.resolve("src/main/java/com/acme/orders/Broken.java");

        Diagnostic diagnostic = JpaEvidenceFactory.diagnostic(JpaExtractionDiagnosticCodes.READ_FAILED,
                DiagnosticSeverity.WARN, "Unable to read Java source file", project, file, List.of(), List.of(),
                "Check file permissions and retry.", "generation-1", Map.of("exception", "IOException"));

        assertThat(diagnostic.code()).isEqualTo(JpaExtractionDiagnosticCodes.READ_FAILED);
        assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/com/acme/orders/Broken.java");
        assertThat(diagnostic.recommendedAction()).isEqualTo("Check file permissions and retry.");
        assertThat(diagnostic.generationId()).isEqualTo("generation-1");
        assertThat(diagnostic.producer()).isEqualTo("jpa-hibernate");
        assertThat(diagnostic.details()).containsEntry("exception", "IOException");
        assertThat(diagnostic.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.snippet()).isEqualTo(JpaExtractionDiagnosticCodes.READ_FAILED));
    }

    @Test
    void relativizeReturnsOriginalPathWhenFileIsOutsideProjectRoot() {
        assertThat(JpaEvidenceFactory.relativize(Path.of("/workspace/project"), Path.of("/tmp/Outside.java")))
                .isEqualTo("/tmp/Outside.java");
    }
}
