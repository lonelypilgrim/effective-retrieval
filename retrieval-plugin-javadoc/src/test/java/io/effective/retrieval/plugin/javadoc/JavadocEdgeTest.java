package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T017 (SC-006, FR-019/FR-021, contracts/diagnostics.md) — each tolerant-parsing edge case yields
 * EXACTLY its diagnostic code + severity and the expected (possibly partial) artifact set with NO
 * uncaught exception.
 */
class JavadocEdgeTest {

    private JavadocTestSupport.Extraction edge() {
        return JavadocTestSupport.extract(JavadocTestSupport.EDGE_ROOT, JavadocHtmlExtractor.DEFAULT_ROOTS);
    }

    @Test
    void unrecognizedLayoutIsSkippedWithWarn() {
        JavadocTestSupport.Extraction ex = edge();
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.UNRECOGNIZED_LAYOUT)).isEqualTo(1);
        assertSeverity(ex.diagnostics(), JavadocDiagnosticCodes.UNRECOGNIZED_LAYOUT, DiagnosticSeverity.WARN);
        assertThat(ex.artifacts())
                .noneMatch(a -> a.sourceLocation().endsWith("UnrecognizedLayout.html"));
    }

    @Test
    void missingClassSectionEmitsClassWithEmptyBodyAndWarn() {
        JavadocTestSupport.Extraction ex = edge();
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.MISSING_CLASS_SECTION)).isEqualTo(1);
        assertSeverity(ex.diagnostics(), JavadocDiagnosticCodes.MISSING_CLASS_SECTION, DiagnosticSeverity.WARN);
        Artifact classArtifact = ex.byId("javadoc.class:org.example.edge.MissingClassSection");
        assertThat(classArtifact.fields().get("docBody")).isEqualTo("");
        // The method section IS still emitted.
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_METHOD))
                .contains("javadoc.method:org.example.edge.MissingClassSection#ping(String)");
    }

    @Test
    void duplicateSectionFirstWinsWithWarn() {
        JavadocTestSupport.Extraction ex = edge();
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.DUPLICATE_SECTION)).isEqualTo(1);
        assertSeverity(ex.diagnostics(), JavadocDiagnosticCodes.DUPLICATE_SECTION, DiagnosticSeverity.WARN);
        long runCount = ex.idsOfKind(JavadocArtifactFactory.KIND_METHOD).stream()
                .filter(id -> id.equals("javadoc.method:org.example.edge.DuplicateSection#run(int)"))
                .count();
        assertThat(runCount).isEqualTo(1);
        // First wins — the first declaration's body is retained.
        Artifact run = ex.byId("javadoc.method:org.example.edge.DuplicateSection#run(int)");
        assertThat((String) run.fields().get("docBody")).contains("First declaration wins");
    }

    @Test
    void unparseableMethodAnchorIsBestEffortHeuristicWithWarn() {
        JavadocTestSupport.Extraction ex = edge();
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.UNPARSEABLE_METHOD_ANCHOR)).isEqualTo(1);
        assertSeverity(ex.diagnostics(), JavadocDiagnosticCodes.UNPARSEABLE_METHOD_ANCHOR,
                DiagnosticSeverity.WARN);
        // Best-effort id has NO fabricated (...) — the id ends with the bare captured name, no parens.
        Artifact method = ex.artifacts().stream()
                .filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .filter(a -> a.id().contains("malformedAnchorNoParen"))
                .findFirst().orElseThrow();
        assertThat(method.id()).isEqualTo(
                "javadoc.method:org.example.edge.UnparseableAnchor#malformedAnchorNoParen()");
        assertThat(method.evidence().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void nonJavadocHtmlIsSkippedWithInfo() {
        JavadocTestSupport.Extraction ex = edge();
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.NON_JAVADOC_HTML)).isEqualTo(1);
        assertSeverity(ex.diagnostics(), JavadocDiagnosticCodes.NON_JAVADOC_HTML, DiagnosticSeverity.INFO);
        assertThat(ex.artifacts()).noneMatch(a -> a.sourceLocation().endsWith("index.html"));
    }

    @Test
    void oversizedFileIsSkippedWithInfo() {
        List<Diagnostic> diags = new ArrayList<>();
        JavadocHtmlExtractor extractor = new JavadocHtmlExtractor(
                JavadocHtmlExtractor.DEFAULT_ROOTS, 5000, 2000, 10L /* tiny byte cap */);
        byte[] big = "<html><body>this is more than ten bytes</body></html>"
                .getBytes(StandardCharsets.UTF_8);
        List<Artifact> artifacts = extractor.extractFromContent("apidocs/Big.html", big, diags::add);
        assertThat(artifacts).isEmpty();
        assertThat(diags).hasSize(1);
        assertThat(diags.get(0).code()).isEqualTo(JavadocDiagnosticCodes.FILE_TOO_LARGE);
        assertThat(diags.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void unreadableFileEmitsParseFailureWarnNoCrash(@TempDir Path tempDir) throws Exception {
        Path apidocs = tempDir.resolve("apidocs");
        Files.createDirectories(apidocs);
        Path html = apidocs.resolve("Broken.html");
        Files.writeString(html, "<html><body>content</body></html>");
        // Remove read permission so the file is discovered (regular .html) but the read fails →
        // parse_failure (no crash). Skip on filesystems that ignore POSIX perms (assume true → test
        // is a no-op there rather than a false failure).
        try {
            Files.setPosixFilePermissions(html, java.util.Set.of());
        } catch (UnsupportedOperationException ex) {
            return; // non-POSIX FS: cannot make unreadable deterministically
        }
        org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(html),
                "running as root or FS ignores perms — cannot make file unreadable");

        List<Diagnostic> diags = new ArrayList<>();
        JavadocHtmlExtractor extractor = new JavadocHtmlExtractor(
                JavadocHtmlExtractor.DEFAULT_ROOTS, 5000, 2000,
                JavadocRetrievalPlugin.DEFAULT_FILE_BYTE_CAP);
        List<Artifact> artifacts = extractor.extract(tempDir, diags::add, p -> true);
        assertThat(artifacts).isEmpty();
        assertThat(diags).anyMatch(d -> d.code().equals(JavadocDiagnosticCodes.PARSE_FAILURE)
                && d.severity() == DiagnosticSeverity.WARN);
    }

    @Test
    void symlinkEscapingProjectRootEmitsUnsafePathWarnNoArtifactInTreeStillParses(@TempDir Path tempDir)
            throws Exception {
        Path projectRoot = tempDir.resolve("project");
        Path apidocs = projectRoot.resolve("apidocs");
        Path realDir = apidocs.resolve("real");
        Files.createDirectories(realDir);
        // In-tree, valid Javadoc page (copied from the real matrix fixture) — must still parse.
        Path source = JavadocTestSupport.MATRIX_ROOT.resolve(
                "apidocs/org/example/matrix/Patient.html");
        Path inTree = realDir.resolve("Doc.html");
        Files.copy(source, inTree);

        // A target file OUTSIDE the project root, and a symlink inside apidocs pointing at it.
        Path outside = tempDir.resolve("outside.html");
        Files.copy(source, outside);
        Path link = apidocs.resolve("link.html");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException ex) {
            return; // FS without symlink support — cannot exercise the escape deterministically.
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isSymbolicLink(link),
                "symlink not created — FS does not support symlinks");

        List<Diagnostic> diags = new ArrayList<>();
        JavadocHtmlExtractor extractor = new JavadocHtmlExtractor(
                JavadocHtmlExtractor.DEFAULT_ROOTS,
                JavadocRetrievalPlugin.DEFAULT_CLASS_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_METHOD_BODY_CAP,
                JavadocRetrievalPlugin.DEFAULT_FILE_BYTE_CAP);
        List<Artifact> artifacts = extractor.extract(projectRoot, diags::add, p -> true);

        // Exactly one unsafe_path WARN for the escaping symlink, which produced NO artifact.
        assertThat(diags.stream().filter(d -> d.code().equals(JavadocDiagnosticCodes.UNSAFE_PATH)))
                .hasSize(1);
        assertSeverity(diags, JavadocDiagnosticCodes.UNSAFE_PATH, DiagnosticSeverity.WARN);
        assertThat(artifacts).noneMatch(a -> a.sourceLocation().endsWith("link.html"));
        // The in-tree page still parsed into its class artifact.
        assertThat(artifacts)
                .anyMatch(a -> a.id().equals("javadoc.class:org.example.matrix.Patient"));
    }

    private static void assertSeverity(List<Diagnostic> diags, String code, DiagnosticSeverity severity) {
        diags.stream().filter(d -> d.code().equals(code))
                .forEach(d -> assertThat(d.severity()).isEqualTo(severity));
    }
}
