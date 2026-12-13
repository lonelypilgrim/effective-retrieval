package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 259 lane (b) — the testdef discovery layer: testdef-directory globbing, the {@code <test-suite>}
 * root sniff, multi-suite parsing with correct 1-based lines, {@code /target/} exclusion, the {@code accept}
 * predicate, non-test-suite skip, and the inertness gate.
 */
class OfbizTestdefDiscoveryTest {

    @TempDir
    Path project;

    @Test
    void discoversMultipleSuiteReferencesWithLines() throws IOException {
        write("framework/a/testdef/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"      // 1
                        + "<test-suite suite-name=\"a\">\n"               // 2
                        + "  <junit-test-suite class-name=\"com.x.OneTests\"/>\n"   // 3
                        + "  <junit-test-suite class-name=\"com.x.TwoTests\"/>\n"   // 4
                        + "</test-suite>\n");

        OfbizTestdefDiscovery.TestdefModel model =
                OfbizTestdefDiscovery.discover(project, r -> true);

        assertThat(model.references()).extracting(OfbizTestdefDiscovery.SuiteReference::className)
                .containsExactly("com.x.OneTests", "com.x.TwoTests");
        assertThat(model.references()).extracting(OfbizTestdefDiscovery.SuiteReference::line)
                .containsExactly(3, 4);
        assertThat(model.failures()).isEmpty();
    }

    @Test
    void nonTestSuiteRootIsSkippedBySniff() throws IOException {
        // A file under testdef/ whose root is NOT <test-suite> is ignored.
        write("framework/a/testdef/notasuite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<entitymodel/>\n");

        assertThat(OfbizTestdefDiscovery.discover(project, r -> true).isEmpty()).isTrue();
    }

    @Test
    void filesOutsideTestdefDirectoryAreIgnored() throws IOException {
        write("framework/a/other/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite><junit-test-suite class-name=\"com.x.Tests\"/></test-suite>\n");

        assertThat(OfbizTestdefDiscovery.discover(project, r -> true).isEmpty()).isTrue();
    }

    @Test
    void targetDirectoryIsExcluded() throws IOException {
        write("target/testdef/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite><junit-test-suite class-name=\"com.x.Tests\"/></test-suite>\n");

        assertThat(OfbizTestdefDiscovery.discover(project, r -> true).isEmpty()).isTrue();
    }

    @Test
    void acceptPredicateExcludesRejectedPaths() throws IOException {
        write("framework/a/testdef/suite.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite><junit-test-suite class-name=\"com.x.Tests\"/></test-suite>\n");

        assertThat(OfbizTestdefDiscovery.discover(project, r -> false).isEmpty()).isTrue();
    }

    @Test
    void malformedTestSuiteRootYieldsParseFailureNotReferences() throws IOException {
        // Root sniffs as <test-suite> but the body is malformed (unterminated) → a ParseFailure, no refs.
        write("framework/a/testdef/broken.xml",
                "<test-suite suite-name=\"a\">\n  <junit-test-suite class-name=\"com.x.T\n");

        OfbizTestdefDiscovery.TestdefModel model =
                OfbizTestdefDiscovery.discover(project, r -> true);

        assertThat(model.references()).isEmpty();
        assertThat(model.failures()).extracting(OfbizTestdefDiscovery.ParseFailure::sourcePath)
                .containsExactly("framework/a/testdef/broken.xml");
        assertThat(model.failures()).extracting(OfbizTestdefDiscovery.ParseFailure::detail)
                .containsExactly("syntax error");
        assertThat(model.isEmpty()).isFalse(); // a failure is still "not inert" (a diagnostic is owed).
    }

    @Test
    void wellFormedAndMalformedFilesCoexist() throws IOException {
        write("framework/ok/testdef/ok.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"ok\">\n"
                        + "  <junit-test-suite class-name=\"com.x.OkTests\"/>\n"
                        + "</test-suite>\n");
        write("framework/bad/testdef/bad.xml",
                "<test-suite><junit-test-suite class-name=\"unterminated\n");

        OfbizTestdefDiscovery.TestdefModel model =
                OfbizTestdefDiscovery.discover(project, r -> true);

        assertThat(model.references()).extracting(OfbizTestdefDiscovery.SuiteReference::className)
                .containsExactly("com.x.OkTests");
        assertThat(model.failures()).hasSize(1);
    }

    @Test
    void emptyProjectIsInert() {
        assertThat(OfbizTestdefDiscovery.discover(project, r -> true).isEmpty()).isTrue();
        assertThat(OfbizTestdefDiscovery.discover(null, r -> true).isEmpty()).isTrue();
    }

    private void write(String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
