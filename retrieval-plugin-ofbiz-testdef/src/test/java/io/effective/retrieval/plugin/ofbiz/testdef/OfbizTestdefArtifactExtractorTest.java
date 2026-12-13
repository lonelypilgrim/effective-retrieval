package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 259 lane (b) — testdef artifact extraction: suite-reference parsing, the read-model-traversable
 * {@code test.junit.method} source, the {@code test.suite.junit} evidence carrier, inertness, XXE safety,
 * commented-element skipping, and malformed-file robustness.
 */
class OfbizTestdefArtifactExtractorTest {

    @TempDir
    Path project;

    // T040 (artifact half) — a testdef suite mints the evidence carrier + the test.junit.method source
    // attributed to X.
    @Test
    void suiteReferenceMintsEvidenceAndTraversableSource() throws IOException {
        write("framework/base/testdef/basetests.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"basetests\">\n"
                        + "  <test-case case-name=\"foo\">\n"
                        + "    <junit-test-suite class-name=\"com.x.FooTests\"/>\n"
                        + "  </test-case>\n"
                        + "</test-suite>\n");

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context());

        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "test.suite.junit:com.x.FooTests@framework/base/testdef/basetests.xml:4",
                "test.junit.method:com.x.FooTests#ofbizTestdefSuite");
        Artifact source = artifacts.stream()
                .filter(a -> "test.junit.method".equals(a.kind())).findFirst().orElseThrow();
        assertThat(source.producer()).isEqualTo("ofbiz-testdef");
        assertThat(source.fields()).containsEntry("testClass", "com.x.FooTests");
        assertThat(source.evidence()).singleElement().satisfies(e -> {
            assertThat(e.sourcePath()).isEqualTo("framework/base/testdef/basetests.xml");
            assertThat(e.lineStart()).isEqualTo(4);
            assertThat(e.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
    }

    // T042 — no testdef fixture → EXACTLY zero artifacts, zero diagnostics.
    @Test
    void noTestdefFixtureIsFullyInert() throws IOException {
        write("src/main/java/com/x/Foo.java", "package com.x; class Foo {}\n");
        ExtractionContext context = context();

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context);

        assertThat(artifacts).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    // T044 — a commented-out <junit-test-suite> never reaches StAX → no source artifact.
    @Test
    void commentedSuiteReferenceIsSkipped() throws IOException {
        write("framework/base/testdef/basetests.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"basetests\">\n"
                        + "  <!-- <junit-test-suite class-name=\"com.x.CommentedTests\"/> -->\n"
                        + "</test-suite>\n");

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context());

        assertThat(artifacts).isEmpty();
    }

    // T047 — malformed file → xml_parse_failure WARN, skipped; a well-formed second file still parses.
    @Test
    void malformedFileEmitsParseFailureAndIsSkipped() throws IOException {
        write("framework/a/testdef/broken.xml",
                "<test-suite><junit-test-suite class-name=\"unterminated\n");
        write("framework/b/testdef/ok.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"ok\">\n"
                        + "  <junit-test-suite class-name=\"com.x.OkTests\"/>\n"
                        + "</test-suite>\n");
        ExtractionContext context = context();

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:com.x.OkTests#ofbizTestdefSuite");
        assertThat(context.diagnostics()).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("ofbiz.testdef.xml_parse_failure");
            assertThat(d.severity().name()).isEqualTo("WARN");
        });
    }

    // Multiple suite refs to the SAME class across files → one deduped test.junit.method source, but a
    // distinct test.suite.junit evidence artifact per (file, line).
    @Test
    void duplicateClassAcrossFilesDedupesSourceButKeepsDistinctSuiteEvidence() throws IOException {
        write("framework/a/testdef/a.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"a\">\n"
                        + "  <junit-test-suite class-name=\"com.x.DupTests\"/>\n"
                        + "</test-suite>\n");
        write("framework/b/testdef/b.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"b\">\n"
                        + "  <junit-test-suite class-name=\"com.x.DupTests\"/>\n"
                        + "</test-suite>\n");

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context());

        List<Artifact> sources = artifacts.stream()
                .filter(a -> "test.junit.method".equals(a.kind())).toList();
        List<Artifact> suites = artifacts.stream()
                .filter(a -> "test.suite.junit".equals(a.kind())).toList();
        assertThat(sources).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.x.DupTests#ofbizTestdefSuite");
        assertThat(suites).hasSize(2);
        assertThat(suites).extracting(Artifact::id).doesNotHaveDuplicates();
    }

    // The suite evidence artifact carries the className field + a valid 1-based evidence line.
    @Test
    void suiteEvidenceArtifactCarriesClassNameAndLine() throws IOException {
        write("framework/x/testdef/s.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"x\">\n"
                        + "  <junit-test-suite class-name=\"com.y.AlphaTests\"/>\n"
                        + "</test-suite>\n");

        Artifact suite = new OfbizTestdefArtifactExtractor().extract(project, context()).stream()
                .filter(a -> "test.suite.junit".equals(a.kind())).findFirst().orElseThrow();

        assertThat(suite.fields()).containsEntry("className", "com.y.AlphaTests");
        assertThat(suite.evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(3);
            assertThat(e.producer()).isEqualTo("ofbiz-testdef");
        });
    }

    // A <junit-test-suite> with no class-name attribute is skipped (no source artifact).
    @Test
    void suiteElementWithoutClassNameIsSkipped() throws IOException {
        write("framework/x/testdef/s.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"x\">\n"
                        + "  <junit-test-suite/>\n"
                        + "  <junit-test-suite class-name=\"com.x.RealTests\"/>\n"
                        + "</test-suite>\n");

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context());

        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:com.x.RealTests#ofbizTestdefSuite");
        // exactly one source (the no-class-name element produced nothing).
        assertThat(artifacts.stream().filter(a -> "test.junit.method".equals(a.kind())).count())
                .isEqualTo(1);
    }

    // A blank class-name (whitespace only) is skipped.
    @Test
    void blankClassNameIsSkipped() throws IOException {
        write("framework/x/testdef/s.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"x\">\n"
                        + "  <junit-test-suite class-name=\"   \"/>\n"
                        + "</test-suite>\n");

        assertThat(new OfbizTestdefArtifactExtractor().extract(project, context())).isEmpty();
    }

    // The class-name is trimmed of surrounding whitespace before becoming the id.
    @Test
    void classNameIsTrimmed() throws IOException {
        write("framework/x/testdef/s.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"x\">\n"
                        + "  <junit-test-suite class-name=\"  com.x.Trimmed  \"/>\n"
                        + "</test-suite>\n");

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context());

        assertThat(artifacts).extracting(Artifact::id)
                .contains("test.junit.method:com.x.Trimmed#ofbizTestdefSuite");
    }

    // The artifact generationId is stamped from the profile hash when present.
    @Test
    void artifactGenerationIdComesFromProfileHash() throws IOException {
        write("framework/x/testdef/s.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"x\">\n"
                        + "  <junit-test-suite class-name=\"com.x.HashTests\"/>\n"
                        + "</test-suite>\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "profile-hash-xyz");
        ExtractionContext context = new ExtractionContext(profile, query -> {
            throw new AssertionError("lookup not expected");
        });

        List<Artifact> artifacts = new OfbizTestdefArtifactExtractor().extract(project, context);

        assertThat(artifacts).allSatisfy(a ->
                assertThat(a.generationId()).isEqualTo("profile-hash-xyz"));
    }

    // A non-testdef-directory file is never read (inert) even if it is a <test-suite>.
    @Test
    void testSuiteOutsideTestdefDirIsInert() throws IOException {
        write("config/suites/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite><junit-test-suite class-name=\"com.x.Tests\"/></test-suite>\n");

        assertThat(new OfbizTestdefArtifactExtractor().extract(project, context())).isEmpty();
    }

    private ExtractionContext context() {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        return new ExtractionContext(profile, query -> {
            throw new AssertionError("Artifact lookup not expected");
        });
    }

    private void write(String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
