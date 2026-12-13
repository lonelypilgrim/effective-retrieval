package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 219 — the JavaParser-based JUnit extractor records the TRUE {@code begin..end} span of each
 * test method (the prior regex scanner collapsed {@code lineEnd} onto the declaration line), while
 * preserving the declaration-line {@code lineStart}, the artifact IDs, and the top-level-type
 * attribution. These tests pin the span, its lexical correctness, detection boundary, nested
 * attribution, and parse-failure degradation with exact assertions.
 */
class JUnitTestMethodSpanTest {

    @Test
    void recordsTrueBeginEndSpanForAMultiLineMethod(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/SpanTest.java",
                "package com.acme;\n"                    // 1
                        + "import org.junit.jupiter.api.Test;\n" // 2
                        + "class SpanTest {\n"                   // 3
                        + "    @Test\n"                          // 4
                        + "    void spans() {\n"                 // 5 <- declaration (name) line
                        + "        int a = 1;\n"                 // 6
                        + "        int b = a + 1;\n"             // 7
                        + "    }\n"                              // 8 <- closing brace
                        + "}\n");                                // 9

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.SpanTest#spans");
        Evidence evidence = artifacts.get(0).evidence().get(0);
        assertThat(evidence.lineStart()).isEqualTo(5);   // declaration line, NOT the @Test line (4)
        assertThat(evidence.lineEnd()).isEqualTo(8);     // the closing brace — the Feature 219 fix
        assertThat(evidence.lineEnd()).isGreaterThan(evidence.lineStart());
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(evidence.producer()).isEqualTo("tests-junit");
    }

    @Test
    void endLineIsLexicallyCorrectWithBracesInStringsCommentsAndLambdas(@TempDir Path project)
            throws IOException {
        write(project, "src/test/java/com/acme/LexTest.java",
                "package com.acme;\n"                             // 1
                        + "import org.junit.jupiter.api.Test;\n"          // 2
                        + "class LexTest {\n"                             // 3
                        + "    @Test\n"                                   // 4
                        + "    void tricky() {\n"                         // 5 <- name line
                        + "        String s = \"a}b\";\n"                 // 6 brace in string
                        + "        // a stray } and { in a comment\n"     // 7 braces in comment
                        + "        Runnable r = () -> { s.trim(); };\n"   // 8 lambda braces
                        + "    }\n"                                       // 9 <- real closing brace
                        + "}\n");                                         // 10

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        Evidence evidence = artifacts.get(0).evidence().get(0);
        assertThat(evidence.lineStart()).isEqualTo(5);
        assertThat(evidence.lineEnd()).isEqualTo(9); // not line 6/7/8 braces — JavaParser is lexically aware
    }

    @Test
    void lineStartIsTheMethodNameLineForAWrappedSignature(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/SigTest.java",
                "package com.acme;\n"                    // 1
                        + "import org.junit.jupiter.api.Test;\n" // 2
                        + "class SigTest {\n"                    // 3
                        + "    @Test\n"                          // 4
                        + "    public\n"                         // 5 modifiers on their own line
                        + "    void\n"                           // 6 return type on its own line
                        + "    wraps(\n"                         // 7 <- the NAME token line
                        + "        int a) {\n"                   // 8
                        + "    }\n"                              // 9 closing brace
                        + "}\n");                                // 10

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        Evidence evidence = artifacts.get(0).evidence().get(0);
        assertThat(evidence.lineStart()).isEqualTo(7);   // the method name's line (excludes annotations)
        assertThat(evidence.lineEnd()).isEqualTo(9);
    }

    @Test
    void excludesJUnit5MetaAnnotationsAndDetectsFullyQualifiedTest(@TempDir Path project)
            throws IOException {
        write(project, "src/test/java/com/acme/MetaTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.*;\n"
                        + "class MetaTest {\n"
                        + "    @Test void real() {}\n"                  // detected
                        + "    @org.junit.jupiter.api.Test void fq() {}\n" // detected (fully-qualified)
                        + "    @ParameterizedTest void param() {}\n"    // excluded
                        + "    @RepeatedTest(2) void repeated() {}\n"   // excluded
                        + "    @TestFactory void factory() {}\n"       // excluded
                        + "    @TestTemplate void template() {}\n"     // excluded
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "test.junit.method:com.acme.MetaTest#real",
                "test.junit.method:com.acme.MetaTest#fq");
    }

    @Test
    void nestedClassMethodsAreAttributedToTheEnclosingTopLevelType(@TempDir Path project)
            throws IOException {
        write(project, "src/test/java/com/acme/OuterTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "import org.junit.jupiter.api.Nested;\n"
                        + "class OuterTest {\n"
                        + "    @Test void outer() {}\n"
                        + "    @Nested class WhenInner {\n"
                        + "        @Test void inner() {}\n"
                        + "    }\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        // Both attributed to the TOP-LEVEL runnable type OuterTest (not OuterTest.WhenInner), so the
        // tests/sibling join + Maven -Dtest selector stay valid (Feature 219 scoping decision).
        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "test.junit.method:com.acme.OuterTest#outer",
                "test.junit.method:com.acme.OuterTest#inner");
        assertThat(artifacts).allSatisfy(artifact ->
                assertThat(artifact.fields()).containsEntry("testClass", "com.acme.OuterTest"));
    }

    @Test
    void unparseableFileEmitsDiagnosticAndIsSkippedWhileSiblingsStillExtract(@TempDir Path project)
            throws IOException {
        write(project, "src/test/java/com/acme/BrokenTest.java",
                "package com.acme;\n"
                        + "class BrokenTest {\n"
                        + "    @Test void boom( {\n"   // syntax error: unbalanced/garbled
                        + "%%% not java %%%\n");
        write(project, "src/test/java/com/acme/GoodTest.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "class GoodTest {\n"
                        + "    @Test void ok() {}\n"
                        + "}\n");
        ExtractionContext context = context(project);

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context);

        // The valid sibling still produces its artifact (no throw); the broken file is skipped.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.GoodTest#ok");
        assertThat(context.diagnostics())
                .anySatisfy(diagnostic -> {
                    assertThat(diagnostic.code()).isEqualTo("tests.parse_failed");
                    assertThat(diagnostic.severity().name()).isEqualTo("WARN");
                    assertThat(diagnostic.producer()).isEqualTo("tests-junit");
                    assertThat(diagnostic.message()).contains("BrokenTest.java");
                });
    }

    @Test
    void oneLineBodylessTestLegitimatelyHasEqualStartAndEnd(@TempDir Path project) throws IOException {
        // A genuinely single-line @Test method: lineStart == lineEnd is CORRECT here (not the bug).
        write(project, "src/test/java/com/acme/OneLineTest.java",
                "package com.acme;\n"                        // 1
                        + "import org.junit.jupiter.api.Test;\n"     // 2
                        + "class OneLineTest {\n"                    // 3
                        + "    @Test void quick() {}\n"              // 4 <- whole method on one line
                        + "}\n");                                    // 5

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        Evidence evidence = artifacts.get(0).evidence().get(0);
        assertThat(evidence.lineStart()).isEqualTo(4);
        assertThat(evidence.lineEnd()).isEqualTo(4);
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void multipleTopLevelTypesAreEachAttributedToTheirOwnType(@TempDir Path project) throws IOException {
        // The old line-scanner attributed ALL @Test methods to the FIRST top-level type (a single
        // mutable className); JavaParser correctly attributes each method to its OWN enclosing
        // top-level type. This pins the intentional (more-correct) behavior change.
        write(project, "src/test/java/com/acme/TwoTypes.java",
                "package com.acme;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "class FirstTest {\n"
                        + "    @Test void a() {}\n"
                        + "}\n"
                        + "class SecondTest {\n"
                        + "    @Test void b() {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "test.junit.method:com.acme.FirstTest#a",
                "test.junit.method:com.acme.SecondTest#b");
    }

    private static ExtractionContext context(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new ExtractionContext(profile, lookup);
    }

    private static void write(Path project, String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
