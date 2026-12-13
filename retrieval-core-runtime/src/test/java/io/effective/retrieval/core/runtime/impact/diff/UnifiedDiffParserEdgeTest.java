package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.FileDiff;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Hunk;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 531 (plan D5): the {@code git diff} header shapes and quoting rules {@code UnifiedDiffParserTest} skips. */
class UnifiedDiffParserEdgeTest {

    @Test
    void octalEscapedUtf8PathsAreDecodedOnEveryHeaderLine() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git "a/src/caf\\303\\251.java" "b/src/caf\\303\\251.java"
                index 1111111..2222222 100644
                --- "a/src/caf\\303\\251.java"
                +++ "b/src/caf\\303\\251.java"
                @@ -2 +2 @@
                -a
                +b
                """);

        assertThat(files).containsExactly(new FileDiff("src/caf\u00e9.java", "src/caf\u00e9.java", Kind.TEXT,
                List.of(new Hunk(2, 1, 2, 1))));
    }

    @Test
    void unquoteDecodesEveryCEscapeAndMultiByteOctal() {
        assertThat(UnifiedDiffParser.unquote("\"a\\tb\\nc\\\\d\\\"e\"")).isEqualTo("a\tb\nc\\d\"e");
        assertThat(UnifiedDiffParser.unquote("\"\\r\\a\\b\\f\\v\"")).isEqualTo("\r\u0007\b\f\u000b");
        assertThat(UnifiedDiffParser.unquote("\"\\101\\102\"")).isEqualTo("AB");
        assertThat(UnifiedDiffParser.unquote("\"\\342\\202\\254 sign\"")).isEqualTo("\u20ac sign");
    }

    @Test
    void unquoteLeavesUnquotedAndDegenerateTextAlone() {
        assertThat(UnifiedDiffParser.unquote("plain\\303.java")).isEqualTo("plain\\303.java");
        assertThat(UnifiedDiffParser.unquote("\"")).isEqualTo("\"");
        assertThat(UnifiedDiffParser.unquote("\"open-only")).isEqualTo("\"open-only");
        assertThat(UnifiedDiffParser.unquote("\"\"")).isEmpty();
    }

    @Test
    void gitHeaderPathsSplitsEachQuotingShape() {
        assertThat(UnifiedDiffParser.gitHeaderPaths("a/x b/y")).containsExactly("x", "y");
        assertThat(UnifiedDiffParser.gitHeaderPaths("a/my file.txt b/my file.txt"))
                .containsExactly("my file.txt", "my file.txt");
        assertThat(UnifiedDiffParser.gitHeaderPaths("a/x b/y.java b/x b/y.java"))
                .containsExactly("x b/y.java", "x b/y.java");
        assertThat(UnifiedDiffParser.gitHeaderPaths("a/one two b/three")).containsExactly("one two", "three");
        assertThat(UnifiedDiffParser.gitHeaderPaths("\"a/t\\tx\" \"b/t\\tx\"")).containsExactly("t\tx", "t\tx");
        assertThat(UnifiedDiffParser.gitHeaderPaths("\"a/q\\\"x\" b/plain")).containsExactly("q\"x", "plain");
        assertThat(UnifiedDiffParser.gitHeaderPaths("a/my plain \"b/q\\\"x\"")).containsExactly("my plain", "q\"x");
    }

    @Test
    void aHeaderOnlyBinaryWhosePathContainsSpaceBSlashKeepsTheWholePath() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/x b/y.bin b/x b/y.bin
                index 1111111..2222222 100644
                Binary files a/x b/y.bin and b/x b/y.bin differ
                """);

        assertThat(files).containsExactly(new FileDiff("x b/y.bin", "x b/y.bin", Kind.BINARY, List.of()));
    }

    @Test
    void addedAndDeletedBinariesHaveOneSide() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/img.bin b/img.bin
                new file mode 100644
                index 0000000..2222222
                Binary files /dev/null and b/img.bin differ
                diff --git a/old.bin b/old.bin
                deleted file mode 100644
                index 3333333..0000000
                Binary files a/old.bin and /dev/null differ
                """);

        assertThat(files).containsExactly(new FileDiff(null, "img.bin", Kind.BINARY, List.of()),
                new FileDiff("old.bin", null, Kind.BINARY, List.of()));
    }

    @Test
    void emptyFilesAddedOrDeletedCarryNoSideLinesAndTakeThePathFromTheGitHeader() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/e.txt b/e.txt
                new file mode 100644
                index 0000000..e69de29
                diff --git a/dir/gone file.txt b/dir/gone file.txt
                deleted file mode 100644
                index e69de29..0000000
                """);

        assertThat(files).containsExactly(new FileDiff(null, "e.txt", Kind.TEXT, List.of()),
                new FileDiff("dir/gone file.txt", null, Kind.TEXT, List.of()));
    }

    @Test
    void copiesKeepTheSourceAndTargetPaths() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/B.java
                similarity index 100%
                copy from src/A.java
                copy to src/B.java
                diff --git a/src/A.java b/src/C.java
                similarity index 80%
                copy from src/A.java
                copy to src/C.java
                index 1111111..2222222 100644
                --- a/src/A.java
                +++ b/src/C.java
                @@ -4,0 +5 @@ class A {
                +  int c;
                """);

        assertThat(files).containsExactly(new FileDiff("src/A.java", "src/B.java", Kind.TEXT, List.of()),
                new FileDiff("src/A.java", "src/C.java", Kind.TEXT, List.of(new Hunk(4, 0, 5, 1))));
    }

    @Test
    void renameLinesWithFromAndToInsideThePathAndOctalQuotingAreReadWhole() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/a from b.java b/src/x to y.java
                similarity index 100%
                rename from src/a from b.java
                rename to src/x to y.java
                diff --git "a/src/caf\\303\\251.java" b/src/cafe.java
                similarity index 100%
                rename from "src/caf\\303\\251.java"
                rename to src/cafe.java
                """);

        assertThat(files).containsExactly(
                new FileDiff("src/a from b.java", "src/x to y.java", Kind.TEXT, List.of()),
                new FileDiff("src/caf\u00e9.java", "src/cafe.java", Kind.TEXT, List.of()));
    }

    @Test
    void addedAndDeletedSubmodulesAreSubmodulesWithOneSide() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/lib b/lib
                new file mode 160000
                index 0000000..1234567
                --- /dev/null
                +++ b/lib
                @@ -0,0 +1 @@
                +Subproject commit 1234567890123456789012345678901234567890
                diff --git a/vendor b/vendor
                deleted file mode 160000
                index 1234567..0000000
                --- a/vendor
                +++ /dev/null
                @@ -1 +0,0 @@
                -Subproject commit 1234567890123456789012345678901234567890
                """);

        assertThat(files).containsExactly(new FileDiff(null, "lib", Kind.SUBMODULE, List.of()),
                new FileDiff("vendor", null, Kind.SUBMODULE, List.of()));
    }

    @Test
    void aModeChangeWithARenameIsTextNotModeOnly() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/a.sh b/b.sh
                old mode 100644
                new mode 100755
                similarity index 100%
                rename from a.sh
                rename to b.sh
                """);

        assertThat(files).containsExactly(new FileDiff("a.sh", "b.sh", Kind.TEXT, List.of()));
    }

    @Test
    void noNewlineMarkersAreNotCountedAsContentLines() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/a.txt b/a.txt
                --- a/a.txt
                +++ b/a.txt
                @@ -3 +3 @@
                -last
                \\ No newline at end of file
                +last!
                \\ No newline at end of file
                diff --git a/b.txt b/b.txt
                --- a/b.txt
                +++ b/b.txt
                @@ -1 +1,2 @@
                -x
                +x
                +y
                \\ No newline at end of file
                @@ -9 +10 @@
                -p
                +q
                """);

        assertThat(files).containsExactly(
                new FileDiff("a.txt", "a.txt", Kind.TEXT, List.of(new Hunk(3, 1, 3, 1))),
                new FileDiff("b.txt", "b.txt", Kind.TEXT, List.of(new Hunk(1, 1, 1, 2), new Hunk(9, 1, 10, 1))));
    }

    @Test
    void zeroWidthSidesAreKeptAsPointsInEitherDirection() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -5,0 +6,2 @@ class A {
                +  int a;
                +  int b;
                @@ -10,3 +12,0 @@ void m() {
                -  x();
                -  y();
                -  z();
                @@ -20 +19 @@
                -old
                +new
                """);

        assertThat(files).singleElement().extracting(FileDiff::hunks)
                .isEqualTo(List.of(new Hunk(5, 0, 6, 2), new Hunk(10, 3, 12, 0), new Hunk(20, 1, 19, 1)));
    }

    @Test
    void aFunctionContextContainingAtSignsDoesNotConfuseTheHunkHeader() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -7,2 +7 @@ String s = "@@ -1 +1 @@";
                -  a();
                -  b();
                +  c();
                @@ -30 +29 @@
                -d
                +e
                """);

        assertThat(files).singleElement().extracting(FileDiff::hunks)
                .isEqualTo(List.of(new Hunk(7, 2, 7, 1), new Hunk(30, 1, 29, 1)));
    }

    @Test
    void aDiffCutShortInsideAHunkKeepsTheHunkItHasRead() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,5 +1,5 @@
                -one
                -two""");

        assertThat(files).containsExactly(
                new FileDiff("src/A.java", "src/A.java", Kind.TEXT, List.of(new Hunk(1, 5, 1, 5))));
    }

    @Test
    void theTabGitAppendsToASpacedSidePathIsNotPartOfThePath() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/my file.java b/src/my file.java
                index 1111111..2222222 100644
                --- a/src/my file.java\t
                +++ b/src/my file.java\t
                @@ -1 +1 @@
                -a
                +b
                diff --git "a/src/t\\tx.java" "b/src/t\\tx.java"
                index 3333333..4444444 100644
                --- "a/src/t\\tx.java"
                +++ "b/src/t\\tx.java"
                @@ -1 +1 @@
                -a
                +b
                """);

        assertThat(files).extracting(FileDiff::oldPath).containsExactly("src/my file.java", "src/t\tx.java");
        assertThat(files).extracting(FileDiff::newPath).containsExactly("src/my file.java", "src/t\tx.java");
    }
}
