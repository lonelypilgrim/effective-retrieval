package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.Artifact;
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
 * Feature 067 — the productionized JUnit extractor: REAL package/FQN read from source, REAL
 * method-declaration line, @Test of any visibility incl. attributes, bounded searchableText, and NO
 * hardcoded {@code com.example.orders} identity (the prototype stub's bug).
 */
class JUnitTestExtractorTest {

    @Test
    void extractsTestMethodsWithRealPackageAndMethodDeclarationLine(@TempDir Path project) throws IOException {
        write(project, "src/test/java/com/acme/orders/OrderServiceTest.java",
                "package com.acme.orders;\n"             // 1
                        + "import org.junit.jupiter.api.Test;\n" // 2
                        + "// the class under test follows\n"    // 3 (comment must not be read as class)
                        + "class OrderServiceTest {\n"           // 4
                        + "    @Test\n"                          // 5
                        + "    void loadsOrder() {\n"            // 6 <- method-declaration line
                        + "    }\n"                              // 7
                        + "    @Test void deletesOrder() {}\n"   // 8 <- same-line annotation
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "test.junit.method:com.acme.orders.OrderServiceTest#loadsOrder",
                "test.junit.method:com.acme.orders.OrderServiceTest#deletesOrder");
        Artifact loads = artifacts.get(0);
        assertThat(loads.kind()).isEqualTo("test.junit.method");
        assertThat(loads.name()).isEqualTo("loadsOrder");
        assertThat(loads.qualifiedName()).isEqualTo("com.acme.orders.OrderServiceTest#loadsOrder");
        assertThat(loads.producer()).isEqualTo("tests-junit");
        assertThat(loads.sourceLocation()).isEqualTo("src/test/java/com/acme/orders/OrderServiceTest.java");
        assertThat(loads.fields()).containsEntry("testClass", "com.acme.orders.OrderServiceTest");
        // Bounded searchableText — never the raw file content.
        assertThat(loads.searchableText()).isEqualTo("loadsOrder com.acme.orders.OrderServiceTest#loadsOrder");
        assertThat(loads.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("tests-junit");
            assertThat(evidence.lineStart()).isEqualTo(6); // method line, not the @Test line (5)
        });
        assertThat(artifacts.get(1).evidence().get(0).lineStart()).isEqualTo(8);
        assertThat(artifacts.toString()).doesNotContain("com.example");
    }

    @Test
    void handlesDefaultPackagePackagePrivateMethodsAndTestAttributes(@TempDir Path project) throws IOException {
        write(project, "src/test/java/BarTest.java",
                "class BarTest {\n"           // 1 (default package)
                        + "  @Test(timeout = 5)\n"   // 2 attributes — must NOT parse "Test" as a method
                        + "  void runs() {}\n"       // 3 package-private (JUnit 5)
                        + "}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id).containsExactly("test.junit.method:BarTest#runs");
        assertThat(artifacts.get(0).qualifiedName()).isEqualTo("BarTest#runs"); // default package → bare FQN
        assertThat(artifacts.get(0).evidence().get(0).lineStart()).isEqualTo(3);
    }

    @Test
    void noTestSourceRootYieldsNothing(@TempDir Path project) {
        assertThat(new JUnitTestArtifactExtractor().extract(project, context(project))).isEmpty();
    }

    @Test
    void convenedFallbackEmitsCodedDiagnosticThroughContext(@TempDir Path project) throws IOException {
        // Feature 103: with no java.test configured, the convention fallback now emits a coded WARN
        // through the ExtractionContext (visible to the coordinator), without changing the artifacts.
        write(project, "src/test/java/com/acme/FooTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class FooTest {\n  @Test void bar() {}\n}\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ExtractionContext context = new ExtractionContext(profile, query -> {
            throw new AssertionError("lookup not expected");
        });

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("test.junit.method:com.acme.FooTest#bar");
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("profile.source_root_fallback");
            assertThat(diagnostic.severity().name()).isEqualTo("WARN");
            assertThat(diagnostic.producer()).isEqualTo("tests-junit");
        });
    }

    @Test
    void classWithoutTestMethodsYieldsNothingAndMultipleClassesAreAllScanned(@TempDir Path project)
            throws IOException {
        write(project, "src/test/java/com/acme/HelperUtil.java",
                "package com.acme;\nclass HelperUtil {\n    void helper() {}\n}\n"); // no @Test
        write(project, "src/test/java/com/acme/AlphaTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class AlphaTest {\n    @Test void a() {}\n}\n");
        write(project, "src/test/java/com/beta/BetaTest.java",
                "package com.beta;\nimport org.junit.jupiter.api.Test;\n"
                        + "class BetaTest {\n    @Test void b() {}\n}\n");

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "test.junit.method:com.acme.AlphaTest#a", "test.junit.method:com.beta.BetaTest#b");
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
