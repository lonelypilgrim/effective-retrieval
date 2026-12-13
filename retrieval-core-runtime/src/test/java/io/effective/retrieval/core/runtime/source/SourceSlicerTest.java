package io.effective.retrieval.core.runtime.source;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 149: unit tests for the shared {@link SourceSlicer} primitive.
 * Tests the full slicer matrix per tasks T005 and T006.
 */
class SourceSlicerTest {

    @TempDir
    Path tempDir;

    // --- sliceRange: exact range ---

    @Test
    void sliceRangeReturnsExactLines() {
        String[] lines = {"line1", "line2", "line3", "line4", "line5"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 2, 4, 0, 200);

        assertThat(result.content()).isEqualTo("line2\nline3\nline4");
        assertThat(result.lineStart()).isEqualTo(2);
        assertThat(result.lineEnd()).isEqualTo(4);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void sliceRangeWithContextExpandsSymmetrically() {
        String[] lines = {"L1", "L2", "L3", "L4", "L5", "L6", "L7"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 3, 5, 1, 200);

        // range [3,5], context 1 → [2,6]
        assertThat(result.content()).isEqualTo("L2\nL3\nL4\nL5\nL6");
        assertThat(result.lineStart()).isEqualTo(2);
        assertThat(result.lineEnd()).isEqualTo(6);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void sliceRangeContextClampedAtFileStart() {
        String[] lines = {"L1", "L2", "L3", "L4"};

        // range [1,1], context 3 → tries [max(1,-2), 4] → clamped to [1, 4]
        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, 1, 3, 200);

        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.lineEnd()).isEqualTo(4);
        assertThat(result.content()).isEqualTo("L1\nL2\nL3\nL4");
    }

    @Test
    void sliceRangeContextClampedAtFileEnd() {
        String[] lines = {"L1", "L2", "L3", "L4"};

        // range [4,4], context 3 → tries [1, 7] → clamped to [1, 4]
        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 4, 4, 3, 200);

        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.lineEnd()).isEqualTo(4);
        assertThat(result.content()).isEqualTo("L1\nL2\nL3\nL4");
    }

    // --- clampFragmentContext ---

    @Test
    void clampFragmentContextMapsNegativeToZero() {
        // fragment-specific clamp: negative → 0 (NOT 2 like SourceSearchRequest.clampContext)
        assertThat(SourceSlicer.clampFragmentContext(-1)).isEqualTo(0);
        assertThat(SourceSlicer.clampFragmentContext(-99)).isEqualTo(0);
        assertThat(SourceSlicer.clampFragmentContext(Integer.MIN_VALUE)).isEqualTo(0);
    }

    @Test
    void clampFragmentContextPassesThroughValidRange() {
        assertThat(SourceSlicer.clampFragmentContext(0)).isEqualTo(0);
        assertThat(SourceSlicer.clampFragmentContext(1)).isEqualTo(1);
        assertThat(SourceSlicer.clampFragmentContext(5)).isEqualTo(5);
        assertThat(SourceSlicer.clampFragmentContext(10)).isEqualTo(10);
    }

    @Test
    void clampFragmentContextCapsAt10() {
        assertThat(SourceSlicer.clampFragmentContext(11)).isEqualTo(10);
        assertThat(SourceSlicer.clampFragmentContext(100)).isEqualTo(10);
        assertThat(SourceSlicer.clampFragmentContext(Integer.MAX_VALUE)).isEqualTo(10);
    }

    // --- maxLineLength truncation ---

    @Test
    void sliceRangeTruncatesLongLinesWithEllipsisMarker() {
        // "…" is a 3-byte UTF-8 single character; the marker adds exactly 1 char
        String[] lines = {"a".repeat(205)};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, 1, 0, 200);

        // truncated at 200 + "…" = 201 chars
        assertThat(result.content()).endsWith("…");
        assertThat(result.content()).hasSize(201);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void sliceRangeTruncatedLineKeepsExactlyMaxLineLengthCharsBeforeMarker() {
        String[] lines = {"x".repeat(250)};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, 1, 0, 200);

        // First 200 chars of 'x', then '…'
        assertThat(result.content()).isEqualTo("x".repeat(200) + "…");
    }

    // --- CRLF stripping ---

    @Test
    void sliceRangeStripsCarriageReturn() {
        String[] lines = {"hello\r", "world\r"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, 2, 0, 200);

        assertThat(result.content()).isEqualTo("hello\nworld");
    }

    // --- empty file (0 lines) ---

    @Test
    void sliceRangeOnEmptyFileReturnsEmptyContent() {
        // text.split("\n", -1) on "" yields [""] → length 1, content ""
        String[] lines = {""};

        // whole-file slice of empty file
        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, lines.length, 0, 200);

        assertThat(result.content()).isEmpty();
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.lineEnd()).isEqualTo(1);
        assertThat(result.truncated()).isFalse();
    }

    // --- single-line file ---

    @Test
    void sliceRangeHandlesSingleLineFile() {
        String[] lines = {"only one line"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, 1, 0, 200);

        assertThat(result.content()).isEqualTo("only one line");
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.lineEnd()).isEqualTo(1);
    }

    // --- final line without trailing newline ---

    @Test
    void sliceRangeIncludesFinalLineWithoutTrailingNewline() {
        String[] lines = {"line1", "line2", "line3 no newline"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 3, 3, 0, 200);

        assertThat(result.content()).isEqualTo("line3 no newline");
    }

    // --- ReadOutcome: binary (NUL byte) ---

    @Test
    void readReturnsBinaryForFileContainingNulByte() throws IOException {
        Path file = tempDir.resolve("binary.bin");
        byte[] bytes = new byte[]{72, 101, 108, 108, 111, 0x00, 87, 111};  // "Hello\0Wo"
        Files.write(file, bytes);

        SourceSlicer.ReadOutcome result = SourceSlicer.read(file, 2 * 1024 * 1024);

        assertThat(result).isInstanceOf(SourceSlicer.ReadOutcome.Binary.class);
    }

    // --- ReadOutcome: missing file ---

    @Test
    void readReturnsMissingForNonExistentFile() {
        Path missing = tempDir.resolve("does-not-exist.txt");

        SourceSlicer.ReadOutcome result = SourceSlicer.read(missing, 2 * 1024 * 1024);

        assertThat(result).isInstanceOf(SourceSlicer.ReadOutcome.Missing.class);
    }

    // --- ReadOutcome: successful read ---

    @Test
    void readReturnsOkForNormalTextFile() throws IOException {
        Path file = tempDir.resolve("normal.txt");
        Files.writeString(file, "Hello\nWorld\n");

        SourceSlicer.ReadOutcome result = SourceSlicer.read(file, 2 * 1024 * 1024);

        assertThat(result).isInstanceOf(SourceSlicer.ReadOutcome.Ok.class);
        SourceSlicer.ReadOutcome.Ok ok = (SourceSlicer.ReadOutcome.Ok) result;
        assertThat(new String(ok.bytes(), StandardCharsets.UTF_8)).isEqualTo("Hello\nWorld\n");
    }

    // --- whole-file slice ---

    @Test
    void wholeFileSliceUsesLineLengthOf1ToLineLength() {
        String[] lines = {"A", "B", "C"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, lines.length, 0, 200);

        assertThat(result.content()).isEqualTo("A\nB\nC");
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.lineEnd()).isEqualTo(3);
    }

    // --- UNBOUNDED-budget parity: sliceRange is NOT truncated by response budget ---

    @Test
    void sliceRangeDoesNotApplyAnyResponseBudgetTruncation() {
        // Build content > 262144 bytes
        String longLine = "x".repeat(2048);
        int lineCount = 200;  // 200 * 2048 = 409600 bytes > 262144
        String[] lines = new String[lineCount];
        for (int i = 0; i < lineCount; i++) {
            lines[i] = longLine;
        }

        // The slicer should return ALL 200 lines joined without any byte-cap truncation
        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, lineCount, 0, 4096);

        // sliceRange does NOT truncate by response size — that is the envelope's job
        // All 200 lines must be present
        String[] returnedLines = result.content().split("\n", -1);
        assertThat(returnedLines).hasSize(lineCount);
        // No response-budget truncation by the slicer itself
        assertThat(result.lineStart()).isEqualTo(1);
        assertThat(result.lineEnd()).isEqualTo(lineCount);
    }

    // --- per-line truncation sets truncated flag ---

    @Test
    void sliceRangeSetsTruncatedFlagWhenAnyLineIsTruncated() {
        String[] lines = {"short", "a".repeat(300), "also short"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, 3, 0, 200);

        assertThat(result.truncated()).isTrue();
    }

    @Test
    void sliceRangeDoesNotSetTruncatedFlagWhenNoLineTruncated() {
        String[] lines = {"hello", "world"};

        SourceSlicer.SliceResult result = SourceSlicer.sliceRange(lines, 1, 2, 0, 200);

        assertThat(result.truncated()).isFalse();
    }

    // --- T006: byte-parity with the legacy snippet window ---

    /**
     * T006 parity: SourceSlicer.sliceRange(lines, matchIndex+1, matchIndex+1, context, maxLineLength)
     * is byte-identical to the legacy private snippet window for the same parameters.
     * Verifies that the extraction did not change the window logic.
     */
    @Test
    void sliceRangeIsByteIdenticalToLegacySnippetWindowForSymmetricContext() {
        // Simulate what the legacy snippet() did for matchIndex=2 (0-based), context=1, maxLine=200
        String[] lines = {"line0", "line1", "line2 the match", "line3", "line4"};
        int matchIndex = 2; // 0-based
        int contextLines = 1;
        int maxLineLength = 200;

        // Legacy behavior: from=max(0,2-1)=1, to=min(4,2+1)=3 → lines[1..3] = "line1\nline2 the match\nline3"
        String legacyExpected = "line1\nline2 the match\nline3";

        // SourceSlicer: matchIndex+1 = 3 (1-based), context 1
        SourceSlicer.SliceResult slice = SourceSlicer.sliceRange(lines, matchIndex + 1, matchIndex + 1, contextLines, maxLineLength);

        assertThat(slice.content()).isEqualTo(legacyExpected);
    }

    @Test
    void sliceRangeSymmetricExpandMatchesLegacySnippetAtFileBoundaries() {
        // Context clamped at start: matchIndex=0, context=3
        String[] lines = {"MATCH", "after1", "after2", "after3", "after4"};
        int matchIndex = 0;
        int contextLines = 3;

        // Legacy: from=max(0,0-3)=0, to=min(4,0+3)=3 → lines[0..3] = "MATCH\nafter1\nafter2\nafter3"
        String legacyExpected = "MATCH\nafter1\nafter2\nafter3";

        SourceSlicer.SliceResult slice = SourceSlicer.sliceRange(lines, matchIndex + 1, matchIndex + 1, contextLines, 200);

        assertThat(slice.content()).isEqualTo(legacyExpected);
    }
}
