package io.effective.retrieval.plugin.junit;

import static org.assertj.core.api.Assertions.assertThat;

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

/**
 * Feature 103 — the JUnit extractor resolves configured {@code java.test} roots from the project
 * profile (authoritative, replace-not-merge), walks ALL of them, falls back to {@code src/test/java}
 * with a coded diagnostic only when none are configured, and reports missing/empty configured roots
 * with coded diagnostics. Generic — neutral module names, no project-specific layout.
 */
class JUnitTestArtifactExtractorRootResolutionTest {

    @TempDir
    Path projectRoot;

    private static final String TEST = "package %s;\nimport org.junit.jupiter.api.Test;\n"
            + "class %s {\n  @Test void %s() {}\n}\n";

    // ---- US1: multi-root extraction --------------------------------------------------------------

    @Test
    void walksAllConfiguredJavaTestRoots() throws IOException {
        write("api/src/test/java/com/acme/api/ApiServiceTest.java",
                String.format(TEST, "com.acme.api", "ApiServiceTest", "apiCovers"));
        write("web/src/test/java/com/acme/web/WebControllerTest.java",
                String.format(TEST, "com.acme.web", "WebControllerTest", "webCovers"));

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot, profile("api/src/test/java", "web/src/test/java"),
                        relativePath -> true);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactlyInAnyOrder(
                "test.junit.method:com.acme.api.ApiServiceTest#apiCovers",
                "test.junit.method:com.acme.web.WebControllerTest#webCovers");
        assertThat(result.artifacts()).extracting(Artifact::sourceLocation).containsExactlyInAnyOrder(
                "api/src/test/java/com/acme/api/ApiServiceTest.java",
                "web/src/test/java/com/acme/web/WebControllerTest.java");
        assertThat(result.artifacts()).allSatisfy(a -> {
            assertThat(a.producer()).isEqualTo("tests-junit");
            assertThat(a.evidence()).singleElement()
                    .satisfies(e -> assertThat(e.lineStart()).isEqualTo(4));
        });
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void configuredRootsReplaceNotMergeTheConventionalRoot() throws IOException {
        write("api/src/test/java/com/acme/api/ConfiguredTest.java",
                String.format(TEST, "com.acme.api", "ConfiguredTest", "kept"));
        write("src/test/java/com/acme/conv/ConventionalTest.java",
                String.format(TEST, "com.acme.conv", "ConventionalTest", "dropped"));

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot, profile("api/src/test/java"), relativePath -> true);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "test.junit.method:com.acme.api.ConfiguredTest#kept");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void nonTestHelpersUnderAConfiguredRootYieldNothing() throws IOException {
        write("moduleA/src/test/java/com/acme/HelperUtil.java",
                "package com.acme;\nclass HelperUtil {\n  void helper() {}\n}\n");
        write("moduleA/src/test/java/com/acme/TwoTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class TwoTest {\n  @Test void a() {}\n  @Test void b() {}\n}\n");

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot, profile("moduleA/src/test/java"), relativePath -> true);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "test.junit.method:com.acme.TwoTest#a", "test.junit.method:com.acme.TwoTest#b");
    }

    // ---- US2: convention fallback ----------------------------------------------------------------

    @Test
    void fallsBackToConventionalRootWithCodedDiagnosticWhenNoneConfigured() throws IOException {
        write("src/test/java/com/acme/FooTest.java",
                String.format(TEST, "com.acme", "FooTest", "bar"));

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot, profile(), relativePath -> true);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.FooTest#bar");
        assertThat(result.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("profile.source_root_fallback");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("tests-junit");
        });
    }

    @Test
    void fallbackDiagnosticStillEmittedWhenConventionalRootAbsent() {
        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot, profile(), relativePath -> true);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_fallback");
    }

    // ---- US3: misconfiguration diagnostics -------------------------------------------------------

    @Test
    void configuredRootsThatYieldNoTestsEmitTestRootsEmpty() throws IOException {
        write("moduleA/src/test/java/com/acme/HelperOnly.java",
                "package com.acme;\nclass HelperOnly {\n  void helper() {}\n}\n");

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot, profile("moduleA/src/test/java"), relativePath -> true);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("tests.test_roots_empty");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("tests-junit");
            assertThat(d.details()).containsKey("roots");
        });
    }

    @Test
    void missingConfiguredRootEmitsSourceRootMissingThenTestRootsEmpty() throws IOException {
        write("present/src/test/java/com/acme/HelperOnly.java",
                "package com.acme;\nclass HelperOnly {\n  void helper() {}\n}\n");

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot,
                        profile("present/src/test/java", "absent/src/test/java"), relativePath -> true);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_missing", "tests.test_roots_empty");
        assertThat(result.diagnostics()).allSatisfy(d -> {
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("tests-junit");
        });
    }

    @Test
    void escapingConfiguredRootIsRejectedAndNeverWalked() throws IOException {
        write("inside/src/test/java/com/acme/InsideTest.java",
                String.format(TEST, "com.acme", "InsideTest", "ok"));

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot,
                        profile("inside/src/test/java", "../escape/src/test/java"), relativePath -> true);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.InsideTest#ok");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_missing");
    }

    @Test
    void noTestRootsEmptyWhenAtLeastOneConfiguredRootYieldsATest() throws IOException {
        write("moduleA/src/test/java/com/acme/HelperOnly.java",
                "package com.acme;\nclass HelperOnly {\n  void helper() {}\n}\n");
        write("moduleB/src/test/java/com/acme/RealTest.java",
                String.format(TEST, "com.acme", "RealTest", "covers"));

        JUnitTestArtifactExtractor.Result result = new JUnitTestArtifactExtractor()
                .extractWithDiagnostics(projectRoot,
                        profile("moduleA/src/test/java", "moduleB/src/test/java"), relativePath -> true);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.RealTest#covers");
        assertThat(result.diagnostics()).isEmpty();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private ProjectProfile profile(String... testRoots) {
        Map<String, List<String>> sourceRoots = testRoots.length == 0
                ? Map.of()
                : Map.of("java.test", List.of(testRoots));
        return new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                sourceRoots, "h103");
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
