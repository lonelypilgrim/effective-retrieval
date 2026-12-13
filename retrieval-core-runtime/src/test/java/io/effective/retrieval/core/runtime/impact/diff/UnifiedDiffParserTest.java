package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.FileDiff;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Hunk;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 531 (T009, plan D5): the {@code --unified=0 -M} diff headers, parsed without reading file content. */
class UnifiedDiffParserTest {

    @Test
    void hunksCarryBothSidesAndAnOmittedCountMeansOne() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                index 1111111..2222222 100644
                --- a/src/A.java
                +++ b/src/A.java
                @@ -3,2 +3,3 @@ class A {
                -  int x;
                -  int y;
                +  int x;
                +  int y;
                +  int z;
                @@ -10 +11,0 @@ void m() {
                -    gone();
                """);

        assertThat(files).containsExactly(new FileDiff("src/A.java", "src/A.java", Kind.TEXT,
                List.of(new Hunk(3, 2, 3, 3), new Hunk(10, 1, 11, 0))));
    }

    @Test
    void contentLinesAreConsumedByCountSoAHeaderLookalikeIsNotAHeader() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -4 +4 @@
                --- a/fake.java
                ++++ b/fake.java
                """);

        assertThat(files).singleElement().extracting(FileDiff::hunks).isEqualTo(List.of(new Hunk(4, 1, 4, 1)));
    }

    @Test
    void addedAndDeletedFilesHaveOneSide() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/New.java b/src/New.java
                new file mode 100644
                index 0000000..3333333
                --- /dev/null
                +++ b/src/New.java
                @@ -0,0 +1,2 @@
                +class New {
                +}
                diff --git a/src/Old.java b/src/Old.java
                deleted file mode 100644
                index 4444444..0000000
                --- a/src/Old.java
                +++ /dev/null
                @@ -1 +0,0 @@
                -class Old {}
                """);

        assertThat(files).containsExactly(
                new FileDiff(null, "src/New.java", Kind.TEXT, List.of(new Hunk(0, 0, 1, 2))),
                new FileDiff("src/Old.java", null, Kind.TEXT, List.of(new Hunk(1, 1, 0, 0))));
    }

    @Test
    void aRenameKeepsBothPathsAndAPureRenameHasNoHunks() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/src/Old.java b/src/New.java
                similarity index 100%
                rename from src/Old.java
                rename to src/New.java
                diff --git a/src/P.java b/src/Q.java
                similarity index 90%
                rename from src/P.java
                rename to src/Q.java
                index 5555555..6666666 100644
                --- a/src/P.java
                +++ b/src/Q.java
                @@ -2 +2 @@
                -a
                +b
                """);

        assertThat(files).containsExactly(
                new FileDiff("src/Old.java", "src/New.java", Kind.TEXT, List.of()),
                new FileDiff("src/P.java", "src/Q.java", Kind.TEXT, List.of(new Hunk(2, 1, 2, 1))));
    }

    @Test
    void binaryModeOnlyAndSubmoduleFilesAreClassifiedFromHeadersWithNoHunks() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/img.png b/img.png
                index 7777777..8888888 100644
                Binary files a/img.png and b/img.png differ
                diff --git a/run.sh b/run.sh
                old mode 100644
                new mode 100755
                diff --git a/lib b/lib
                index abcdef0..1234567 160000
                --- a/lib
                +++ b/lib
                @@ -1 +1 @@
                -Subproject commit abcdef0
                +Subproject commit 1234567
                """);

        assertThat(files).containsExactly(
                new FileDiff("img.png", "img.png", Kind.BINARY, List.of()),
                new FileDiff("run.sh", "run.sh", Kind.MODE_ONLY, List.of()),
                new FileDiff("lib", "lib", Kind.SUBMODULE, List.of()));
    }

    @Test
    void aModeChangeWithContentIsText() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git a/run.sh b/run.sh
                old mode 100644
                new mode 100755
                index 1111111..2222222
                --- a/run.sh
                +++ b/run.sh
                @@ -1 +1 @@
                -echo a
                +echo b
                """);

        assertThat(files).singleElement().extracting(FileDiff::kind).isEqualTo(Kind.TEXT);
    }

    @Test
    void quotedAndSpacedPathsAreUnescaped() {
        List<FileDiff> files = UnifiedDiffParser.parse("""
                diff --git "a/src/q\\"t.java" "b/src/q\\"t.java"
                --- "a/src/q\\"t.java"
                +++ "b/src/q\\"t.java"
                @@ -1 +1 @@
                -a
                +b
                diff --git a/src/with space.java b/src/with space.java
                Binary files a/src/with space.java and b/src/with space.java differ
                """);

        assertThat(files).extracting(FileDiff::newPath).containsExactly("src/q\"t.java", "src/with space.java");
    }

    @Test
    void anEmptyDiffHasNoFiles() {
        assertThat(UnifiedDiffParser.parse("")).isEmpty();
    }
}
