package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FragmentDiagnosticCodes;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 149: unit/integration tests for {@link SourceFragmentService}.
 * Tests T011–T022 in the tasks.md matrix.
 */
class SourceFragmentServiceTest {

    @TempDir
    Path projectRoot;

    // -----------------------------------------------------------------------
    // T011: primary-evidence default span (numeric lines present)
    // -----------------------------------------------------------------------

    @Test
    void primaryEvidenceWithNumericLinesReturnsExactSpan() throws IOException {
        write("src/Foo.java", "line1\nline2\nline3\nline4\nline5\n");
        Artifact artifact = artifact("java.method:Foo#bar", "src/Foo.java", 2, 4);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .doesNotContain(FragmentDiagnosticCodes.ARTIFACT_NOT_FOUND);
        assertThat(result.lineStart()).isEqualTo(2);
        assertThat(result.lineEnd()).isEqualTo(4);
        assertThat(result.content()).isEqualTo("line2\nline3\nline4");
        assertThat(result.evidenceIndex()).isEqualTo(0);
        assertThat(result.note()).isNotBlank();
        assertThat(result.generationId()).isEqualTo(artifact.generationId());
        assertThat(result.truncated()).isFalse();
        assertThat(result.artifactId()).isEqualTo(artifact.id());
    }

    // -----------------------------------------------------------------------
    // T013: contextLines widens span symmetrically; clamp variants
    // -----------------------------------------------------------------------

    @Test
    void contextLinesThreeWidensSpanSymmetrically() throws IOException {
        write("src/Foo.java", lines(10));
        Artifact artifact = artifact("java.method:Foo#bar", "src/Foo.java", 4, 6);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 3, Integer.MAX_VALUE, id -> Optional.of(artifact));

        // [4-3, 6+3] = [1, 9] (file has 10 lines)
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.lineEnd()).isEqualTo(9);
    }

    @Test
    void contextLinesNegativeOneClampsToZero() throws IOException {
        write("src/Foo.java", "line1\nline2\nline3\nline4\nline5\n");
        Artifact artifact = artifact("java.method:Foo#bar", "src/Foo.java", 2, 4);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, -1, Integer.MAX_VALUE, id -> Optional.of(artifact));

        // contextLines=-1 → clamp to 0 (fragment clamp, NOT 2)
        assertThat(result.lineStart()).isEqualTo(2);
        assertThat(result.lineEnd()).isEqualTo(4);
    }

    @Test
    void contextLinesNinetyNineClampsToTen() throws IOException {
        write("src/Foo.java", lines(30));
        Artifact artifact = artifact("java.method:Foo#bar", "src/Foo.java", 15, 16);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 99, Integer.MAX_VALUE, id -> Optional.of(artifact));

        // contextLines capped at 10: [15-10, 16+10] = [5, 26]
        assertThat(result.lineStart()).isEqualTo(5);
        assertThat(result.lineEnd()).isEqualTo(26);
    }

    // -----------------------------------------------------------------------
    // T014: evidenceIndex selection and out-of-range
    // -----------------------------------------------------------------------

    @Test
    void evidenceIndexOneSelectsSecondEvidence() throws IOException {
        write("src/A.java", "A1\nA2\nA3\n");
        write("src/B.java", "B1\nB2\nB3\n");
        Artifact artifact = artifactWithTwoEvidence(
                "java.method:M#m",
                "src/A.java", 1, 2,   // evidence[0]
                "src/B.java", 2, 3);  // evidence[1]

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), 1, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.lineStart()).isEqualTo(2);
        assertThat(result.lineEnd()).isEqualTo(3);
        assertThat(result.content()).isEqualTo("B2\nB3");
        assertThat(result.evidenceIndex()).isEqualTo(1);
    }

    @Test
    void evidenceIndexOutOfRangeAboveSizeReturnsError() throws IOException {
        Artifact artifact = artifact("java.method:Foo#bar", "src/Foo.java", 1, 2);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), 5, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.EVIDENCE_INDEX_OUT_OF_RANGE);
        assertThat(result.diagnostics()).extracting(d -> d.severity())
                .contains(DiagnosticSeverity.ERROR);
        assertThat(result.content()).isNull();
    }

    @Test
    void evidenceIndexNegativeOneReturnsError() throws IOException {
        Artifact artifact = artifact("java.method:Foo#bar", "src/Foo.java", 1, 2);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), -1, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.EVIDENCE_INDEX_OUT_OF_RANGE);
        assertThat(result.content()).isNull();
    }

    // -----------------------------------------------------------------------
    // T015: merged-evidence evidenceIndex=1 (I-2 pin)
    // -----------------------------------------------------------------------

    @Test
    void mergedEvidenceIndexOneSelectsSecondEntry() throws IOException {
        write("src/Primary.java", "P1\nP2\nP3\n");
        write("src/Secondary.java", "S1\nS2\nS3\n");
        Artifact artifact = artifactWithTwoEvidence(
                "db.table:orders",
                "src/Primary.java", 1, 2,
                "src/Secondary.java", 2, 3);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), 1, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.evidenceIndex()).isEqualTo(1);
        assertThat(result.lineStart()).isEqualTo(2);
        assertThat(result.lineEnd()).isEqualTo(3);
        assertThat(result.content()).isEqualTo("S2\nS3");
    }

    // -----------------------------------------------------------------------
    // T016: evidenceIndex=1 where evidence[1] is path-only → whole-file fallback on that entry
    // -----------------------------------------------------------------------

    @Test
    void evidenceIndexOnePathOnlyProducesWholeFileFallbackOnThatPath() throws IOException {
        write("src/Primary.java", "P1\nP2\nP3\n");
        write("src/Secondary.java", "S1\nS2\nS3\n");
        Artifact artifact = artifactWithTwoEvidence(
                "java.method:M#m",
                "src/Primary.java", 1, 3,     // evidence[0]: has lines
                "src/Secondary.java", null, null); // evidence[1]: path-only

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), 1, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        // Should return whole file of src/Secondary.java
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.content()).contains("S1");
        assertThat(result.content()).contains("S3");
    }

    // -----------------------------------------------------------------------
    // T017: path-only evidence → whole-file fallback
    // -----------------------------------------------------------------------

    @Test
    void pathOnlyEvidenceWithNoLineRangeReturnsWholeFile() throws IOException {
        write("src/Config.js", "// config\nkey1=val1\nkey2=val2\n");
        Artifact artifact = artifact("js.file:Config", "src/Config.js", null, null);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.content()).contains("// config");
        assertThat(result.content()).contains("key1=val1");
    }

    @Test
    void pathOnlySmallFileReturnedFullWithTruncatedFalse() throws IOException {
        // File without trailing newline so split yields exactly 3 lines
        write("src/small.txt", "one\ntwo\nthree");
        Artifact artifact = artifact("js.file:small", "src/small.txt", null, null);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.truncated()).isFalse();
        assertThat(result.content()).isEqualTo("one\ntwo\nthree");
    }

    // I-1: budget truncation must recompute lineEnd to echo the ACTUALLY returned span,
    // not the pre-truncation window end.
    @Test
    void budgetTruncationRecomputesLineEndToEchoTheReturnedSpan() throws IOException {
        // 10 lines of "lineNN\n" (7 chars each = 70 chars total). A 25-char budget cuts mid-file.
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 10; i++) {
            sb.append(String.format("line%02d%n", i).replace(System.lineSeparator(), "\n"));
        }
        write("src/big.txt", sb.toString());
        Artifact artifact = artifact("js.file:big", "src/big.txt", null, null);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, 25, id -> Optional.of(artifact));

        assertThat(result.truncated()).isTrue();
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.content().length()).isEqualTo(25);
        // lineEnd echoes what was actually returned: lineStart + newlines in the truncated content.
        int newlines = (int) result.content().chars().filter(c -> c == '\n').count();
        assertThat(result.lineEnd()).isEqualTo(1 + newlines);
        // and it is strictly less than the full file's 10 lines (proves it was recomputed, not echoed).
        assertThat(result.lineEnd()).isLessThan(10);
    }

    @Test
    void wholeFileLargerThanBudgetIsTruncatedAtTheByteCap() throws IOException {
        // ~3000 lines × ~8 chars ≈ 24KB, well over a 4096-char budget.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            sb.append("abcdef\n");
        }
        write("src/huge.txt", sb.toString());
        Artifact artifact = artifact("js.file:huge", "src/huge.txt", null, null);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, 4096, id -> Optional.of(artifact));

        assertThat(result.truncated()).isTrue();
        assertThat(result.content().length()).isEqualTo(4096);
        assertThat(result.lineStart()).isEqualTo(1);
        // ~585 lines fit in 4096 chars (7 chars/line) — far fewer than 3000, proving recompute.
        assertThat(result.lineEnd()).isBetween(1, 600);
    }

    // -----------------------------------------------------------------------
    // T018: fragment.no_location via deriver UNKNOWN/NONE (I-1)
    // -----------------------------------------------------------------------

    @Test
    void evidenceWithNoUsablePathAndNoSourceLocationReturnsNoLocation() throws IOException {
        // Artifact with "unknown" sentinel path (treated as no usable path)
        Artifact artifact = artifactWithUnknownPath("java.class:Foo");

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.NO_LOCATION);
        assertThat(result.diagnostics()).extracting(d -> d.severity())
                .contains(DiagnosticSeverity.ERROR);
        assertThat(result.content()).isNull();
    }

    // -----------------------------------------------------------------------
    // T019: file missing → file_not_found; binary → unreadable
    // -----------------------------------------------------------------------

    @Test
    void resolvedFileMissingOnDiskReturnsFileNotFound() {
        Artifact artifact = artifact("java.class:Missing", "src/DoesNotExist.java", 1, 5);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.FILE_NOT_FOUND);
        assertThat(result.content()).isNull();
    }

    @Test
    void binaryFileReturnsUnreadable() throws IOException {
        Path binary = projectRoot.resolve("src");
        Files.createDirectories(binary);
        Files.write(binary.resolve("binary.bin"), new byte[]{72, 101, 108, 0x00, 111});

        Artifact artifact = artifact("js.file:binary", "src/binary.bin", 1, 2);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.UNREADABLE);
        assertThat(result.content()).isNull();
    }

    // -----------------------------------------------------------------------
    // T020: path-escape → fragment.unsafe_path (dedicated code)
    // -----------------------------------------------------------------------

    @Test
    void pathEscapeReturnsUnsafePathError() throws IOException {
        // Create the file outside the project root
        Path outsideFile = projectRoot.getParent().resolve("outside.txt");
        Files.writeString(outsideFile, "secret content");

        // Artifact points to "../outside.txt" which would escape the project root
        Artifact artifact = artifact("java.class:Foo", "../outside.txt", 1, 1);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.UNSAFE_PATH);
        assertThat(result.content()).isNull();
        // No existence disclosure — content must be null
    }

    // -----------------------------------------------------------------------
    // T021: lineStart past EOF → clamp + fragment.range_out_of_bounds WARN
    // -----------------------------------------------------------------------

    @Test
    void lineStartPastEofClampsToFileEndWithWarn() throws IOException {
        write("src/short.java", "line1\nline2\n");
        // File has 2 actual lines (plus empty last from trailing newline → 3 elements in split)
        Artifact artifact = artifact("java.class:Short", "src/short.java", 10, 15);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.RANGE_OUT_OF_BOUNDS);
        assertThat(result.diagnostics()).extracting(d -> d.severity())
                .contains(DiagnosticSeverity.WARN);
        // Content should still be returned (clamped)
        // (may be empty if entire range past EOF, but no ERROR)
    }

    // -----------------------------------------------------------------------
    // T022: provenance note always present; echoed lineStart/lineEnd; generationId; determinism
    // -----------------------------------------------------------------------

    @Test
    void provenanceNoteIsAlwaysPresentOnSuccess() throws IOException {
        write("src/Foo.java", "line1\nline2\nline3\n");
        Artifact artifact = artifact("java.class:Foo", "src/Foo.java", 1, 2);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.note()).isEqualTo(SourceFragmentService.PROVENANCE_NOTE);
    }

    @Test
    void echoedLineStartAndLineEndReflectActualSpan() throws IOException {
        write("src/Foo.java", lines(20));
        Artifact artifact = artifact("java.class:Foo", "src/Foo.java", 5, 10);

        FragmentResult resultNoCtx = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));
        assertThat(resultNoCtx.lineStart()).isEqualTo(5);
        assertThat(resultNoCtx.lineEnd()).isEqualTo(10);

        FragmentResult resultCtx = service().getFragment(
                projectRoot, artifact.id(), null, 2, Integer.MAX_VALUE, id -> Optional.of(artifact));
        // Context 2: [5-2, 10+2] = [3, 12]
        assertThat(resultCtx.lineStart()).isEqualTo(3);
        assertThat(resultCtx.lineEnd()).isEqualTo(12);
    }

    @Test
    void generationIdMatchesArtifactGenerationId() throws IOException {
        write("src/Foo.java", "line1\nline2\n");
        Artifact artifact = artifact("java.class:Foo", "src/Foo.java", 1, 1);

        FragmentResult result = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(result.generationId()).isEqualTo(artifact.generationId());
    }

    @Test
    void sameInputTwiceProducesByteIdenticalResults() throws IOException {
        write("src/Foo.java", "line1\nline2\nline3\n");
        Artifact artifact = artifact("java.class:Foo", "src/Foo.java", 1, 2);

        FragmentResult r1 = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));
        FragmentResult r2 = service().getFragment(
                projectRoot, artifact.id(), null, 0, Integer.MAX_VALUE, id -> Optional.of(artifact));

        assertThat(r1).isEqualTo(r2);
    }

    // -----------------------------------------------------------------------
    // artifact_not_found
    // -----------------------------------------------------------------------

    @Test
    void unknownArtifactIdReturnsArtifactNotFound() {
        FragmentResult result = service().getFragment(
                projectRoot, "java.class:Unknown", null, 0, Integer.MAX_VALUE, id -> Optional.empty());

        assertThat(result.diagnostics()).extracting(d -> d.code())
                .contains(FragmentDiagnosticCodes.ARTIFACT_NOT_FOUND);
        assertThat(result.content()).isNull();
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private SourceFragmentService service() {
        return new SourceFragmentService();
    }

    private Artifact artifact(String id, String sourcePath, Integer lineStart, Integer lineEnd) {
        Evidence ev = new Evidence("test-plugin", sourcePath != null ? sourcePath : "unknown",
                lineStart, lineEnd, null, "test evidence", Confidence.EXACT);
        String sourceLocation = sourcePath != null ? (lineStart != null
                ? sourcePath + ":L" + lineStart + (lineEnd != null ? "-L" + lineEnd : "")
                : sourcePath) : null;
        return new Artifact(id, id.split(":")[0], "root",
                id.split(":")[1], id,
                "test artifact", "searchable", sourceLocation,
                Map.of(), "test-plugin", "gen-test-1", List.of(ev));
    }

    private Artifact artifactWithUnknownPath(String id) {
        Evidence ev = new Evidence("test-plugin", "unknown",
                null, null, null, "test evidence", Confidence.INFERRED);
        return new Artifact(id, id.split(":")[0], "root",
                id.split(":")[1], id,
                "test artifact", "searchable", null,
                Map.of(), "test-plugin", "gen-test-1", List.of(ev));
    }

    private Artifact artifactWithTwoEvidence(String id,
            String path1, Integer start1, Integer end1,
            String path2, Integer start2, Integer end2) {
        Evidence ev1 = new Evidence("test-plugin", path1 != null ? path1 : "unknown",
                start1, end1, null, "evidence 1", Confidence.EXACT);
        Evidence ev2 = new Evidence("test-plugin", path2 != null ? path2 : "unknown",
                start2, end2, null, "evidence 2", Confidence.INFERRED);
        String sourceLocation = path1 != null ? (start1 != null
                ? path1 + ":L" + start1 + (end1 != null ? "-L" + end1 : "")
                : path1) : null;
        return new Artifact(id, id.split(":")[0], "root",
                id.split(":")[1], id,
                "test artifact", "searchable", sourceLocation,
                Map.of(), "test-plugin", "gen-test-1", List.of(ev1, ev2));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** Returns N lines like "line1\nline2\n...lineN\n" */
    private String lines(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            sb.append("line").append(i).append('\n');
        }
        return sb.toString();
    }
}
