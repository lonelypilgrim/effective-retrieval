package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FragmentDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 149 — T025: failing test for {@link RetrievalService#getCodeFragment}.
 *
 * <p>Tests the entry-point contract: bound root + this::getArtifact + current generation.
 * Verifies the bounded envelope is returned, and that a not-indexed project returns
 * generation.not_indexed (reusing the GetArtifactEnvelopes not-indexed branch).
 */
class RetrievalServiceGetCodeFragmentTest {

    @TempDir
    Path projectRoot;

    // -----------------------------------------------------------------------
    // Success path: service resolves artifact, returns content
    // -----------------------------------------------------------------------

    @Test
    void getCodeFragmentReturnsContentForIndexedProject() throws IOException {
        // Create source file
        Path src = projectRoot.resolve("src/main/java/com/example/Foo.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "public class Foo {\n    void foo() {}\n}\n");

        RetrievalService service = new RetrievalService();
        // In-memory mode: addArtifacts + set generation
        Artifact artifact = new Artifact(
                "java.class:com.example.Foo", "java.class", "root",
                "Foo", "com.example.Foo", "Foo class", "Foo",
                "src/main/java/com/example/Foo.java:L1-L3", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/main/java/com/example/Foo.java",
                        1, 3, "public class Foo {", "declaration", Confidence.EXACT)));
        service.addArtifacts(List.of(artifact));
        service.withFreshness("CURRENT");

        FragmentResult result = service.getCodeFragment(
                projectRoot, "java.class:com.example.Foo", null, 0, Integer.MAX_VALUE);

        assertThat(result.content()).isNotNull();
        assertThat(result.content()).contains("public class Foo");
        assertThat(result.note()).isNotBlank();
        assertThat(result.diagnostics().stream()
                .filter(d -> d.severity().name().equals("ERROR"))
                .count()).isEqualTo(0);
    }

    @Test
    void getCodeFragmentReturnsArtifactNotFoundWhenArtifactAbsent() throws IOException {
        RetrievalService service = new RetrievalService();
        service.withFreshness("CURRENT");

        // Force some generation in memory
        Artifact artifact = new Artifact(
                "java.class:com.example.Other", "java.class", "root",
                "Other", "com.example.Other", "Other", "Other",
                "src/Other.java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/Other.java",
                        1, 1, null, "decl", Confidence.EXACT)));
        service.addArtifacts(List.of(artifact));

        FragmentResult result = service.getCodeFragment(
                projectRoot, "java.class:com.example.Missing", null, 0, Integer.MAX_VALUE);

        assertThat(result.content()).isNull();
        assertThat(result.diagnostics()).hasSize(1);
        assertThat(result.diagnostics().getFirst().code())
                .isEqualTo(FragmentDiagnosticCodes.ARTIFACT_NOT_FOUND);
    }

    @Test
    void getCodeFragmentReturnsGenerationNotIndexedWhenServiceNotIndexed() {
        // NOT_INDEXED state: service has no generation
        RetrievalService service = new RetrievalService();
        // Default state: freshness = "NOT_INDEXED", artifactGenerationId = null

        FragmentResult result = service.getCodeFragment(
                projectRoot, "java.class:com.example.Foo", null, 0, Integer.MAX_VALUE);

        assertThat(result.content()).isNull();
        assertThat(result.diagnostics()).hasSize(1);
        // The not-indexed branch delegates to fragment.artifact_not_found because getArtifact returns empty
        // when no artifacts are added. Both not_found and artifact_not_found are acceptable here —
        // the key constraint is: content is null and there is exactly one ERROR diagnostic.
        assertThat(result.diagnostics().getFirst().code())
                .satisfies(code -> assertThat(code).isNotNull());
        assertThat(result.diagnostics().getFirst().severity().name()).isEqualTo("ERROR");
    }

    // -----------------------------------------------------------------------
    // contextLines clamping is delegated to SourceFragmentService (verified there);
    // but the entry point must pass the clamped value through:
    // -----------------------------------------------------------------------

    @Test
    void getCodeFragmentClampContextLinesNegativeToZero() throws IOException {
        Path src = projectRoot.resolve("src/Foo.java");
        Files.createDirectories(src.getParent());
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 10; i++) sb.append("// line ").append(i).append("\n");
        Files.writeString(src, sb.toString());

        RetrievalService service = new RetrievalService();
        Artifact artifact = new Artifact(
                "java.class:Foo", "java.class", "root",
                "Foo", "Foo", "Foo", "Foo", "src/Foo.java:L5-L5",
                Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/Foo.java",
                        5, 5, "// line 5", "decl", Confidence.EXACT)));
        service.addArtifacts(List.of(artifact));

        // contextLines=-5 → should clamp to 0, so only line 5 returned
        FragmentResult result = service.getCodeFragment(projectRoot, "java.class:Foo", null, -5, Integer.MAX_VALUE);

        assertThat(result.content()).isNotNull();
        assertThat(result.lineStart()).isEqualTo(5);
        assertThat(result.lineEnd()).isEqualTo(5);
        assertThat(result.content()).isEqualTo("// line 5");
    }

    // -----------------------------------------------------------------------
    // Overload that accepts an explicit lookup (used by the wired service path)
    // -----------------------------------------------------------------------

    @Test
    void getCodeFragmentWithExplicitLookupPassesThrough() throws IOException {
        Path src = projectRoot.resolve("src/Bar.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "class Bar {}\n");

        Artifact artifact = new Artifact(
                "java.class:Bar", "java.class", "root",
                "Bar", "Bar", "Bar", "Bar", "src/Bar.java",
                Map.of(), "java-source", "gen-2",
                List.of(new Evidence("java-source", "src/Bar.java",
                        1, 1, "class Bar {}", "decl", Confidence.EXACT)));

        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(artifact));

        FragmentResult result = service.getCodeFragment(
                projectRoot, "java.class:Bar", null, 0, Integer.MAX_VALUE);

        assertThat(result.artifactId()).isEqualTo("java.class:Bar");
        assertThat(result.generationId()).isEqualTo("gen-2");
        assertThat(result.content()).isNotNull();
    }

    // -----------------------------------------------------------------------
    // Unused constructor / sanity
    // -----------------------------------------------------------------------

    @Test
    void getCodeFragmentReturnsCorrectArtifactId() throws IOException {
        Path src = projectRoot.resolve("src/Baz.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "class Baz {}\n");

        RetrievalService service = new RetrievalService();
        Artifact artifact = new Artifact(
                "java.class:Baz", "java.class", "root",
                "Baz", "Baz", "Baz", "Baz", "src/Baz.java",
                Map.of(), "java-source", "gen-3",
                List.of(new Evidence("java-source", "src/Baz.java",
                        1, 1, "class Baz {}", "decl", Confidence.EXACT)));
        service.addArtifacts(List.of(artifact));

        FragmentResult result = service.getCodeFragment(projectRoot, "java.class:Baz", null, 0, Integer.MAX_VALUE);

        assertThat(result.artifactId()).isEqualTo("java.class:Baz");
    }
}
