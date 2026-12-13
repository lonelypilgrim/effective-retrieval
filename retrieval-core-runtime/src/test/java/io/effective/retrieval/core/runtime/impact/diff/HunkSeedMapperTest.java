package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import io.effective.retrieval.core.runtime.impact.diff.ArtifactSpanIndex.Span;
import io.effective.retrieval.core.runtime.impact.diff.UnifiedDiffParser.Hunk;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 531 (T009, FR-014, plan D6): changed lines seed the innermost spans; a zero-width point seeds the innermost
 * artifact around both neighbours unless it declares members.
 *
 * <pre>
 *   1 package p;          (no span)
 *   2 import q.X;         (no span)
 *   3 &#64;Ann              T 3..20
 *   4 class T {
 *   5   int f;            F 5..5
 *   6   void a() {        A 6..8
 *   7     x();
 *   8   }
 *   9
 *  10   void b() {        B 10..12
 *  14   ...               X1 14..15 and X2 14..15 (a tie)
 *  20 }
 * </pre>
 */
class HunkSeedMapperTest {

    private static final String PATH = "src/p/T.java";
    private static final String T = "java.class:p.T";
    private static final String F = "java.field:p.T#f";
    private static final String A = "java.method:p.T#a()";
    private static final String B = "java.method:p.T#b()";
    private static final String X1 = "java.method:p.T#x1()";
    private static final String X2 = "java.method:p.T#x2()";
    private static final List<Span> SPANS = List.of(new Span(F, 5, 5), new Span(X1, 14, 15),
            new Span(X2, 14, 15), new Span(A, 6, 8), new Span(B, 10, 12), new Span(T, 3, 20));
    private static final Set<String> TYPES = Set.of(T);

    @Test
    void aChangedLineSeedsTheInnermostSpanOnly() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(7, 1, 7, 1));

        assertThat(mapping.seeds()).containsExactly(Map.entry(A, List.of(range("HEAD", 7, 7))));
        assertThat(mapping.unmapped()).isEmpty();
    }

    @Test
    void everyArtifactSharingTheSmallestSpanIsSeeded() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(14, 1, 14, 2));

        assertThat(mapping.seeds()).containsOnlyKeys(X1, X2);
        assertThat(mapping.seeds().get(X1)).containsExactly(range("HEAD", 14, 15));
    }

    @Test
    void linesInNoSpanAreOneMergedUnmappedRegion() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(1, 2, 1, 2));

        assertThat(mapping.seeds()).isEmpty();
        assertThat(mapping.unmapped()).containsExactly(
                new UnmappedRegion(PATH, "HEAD", 1, 2, "NO_ARTIFACT_SPAN", null));
    }

    @Test
    void aClassAnnotationLineSeedsTheType() {
        assertThat(map("HEAD", new Hunk(3, 1, 3, 1)).seeds()).containsOnlyKeys(T);
    }

    @Test
    void aDeletionPointBetweenMembersIsAPointInTheTypeBody() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(10, 3, 9, 0));

        assertThat(mapping.seeds()).isEmpty();
        assertThat(mapping.unmapped()).containsExactly(
                new UnmappedRegion(PATH, "HEAD", 9, 9, "POINT_IN_TYPE_BODY", T));
    }

    @Test
    void aDeletionPointInsideAMethodSeedsTheMethod() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(8, 1, 7, 0));

        assertThat(mapping.seeds()).containsExactly(Map.entry(A, List.of(range("HEAD", 7, 7))));
    }

    @Test
    void anInsertionPointIsReadOnTheBaseSideWhenTheBaseIsMapped() {
        HunkSeedMapper.Mapping mapping = map("BASE", new Hunk(7, 0, 8, 2));

        assertThat(mapping.seeds()).containsExactly(Map.entry(A, List.of(range("BASE", 7, 7))));
    }

    @Test
    void aFileStartPointUsesItsOneNeighbour() {
        List<Span> spans = List.of(new Span(A, 1, 3), new Span(T, 1, 9));

        HunkSeedMapper.Mapping mapping = HunkSeedMapper.map(PATH, "HEAD", List.of(new Hunk(1, 1, 0, 0)), 9, spans,
                TYPES::contains);

        assertThat(mapping.seeds()).containsExactly(Map.entry(A, List.of(range("HEAD", 1, 1))));
    }

    @Test
    void aFileEndPointUsesItsOneNeighbour() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(21, 2, 20, 0));

        assertThat(mapping.unmapped()).containsExactly(
                new UnmappedRegion(PATH, "HEAD", 20, 20, "POINT_IN_TYPE_BODY", T));
    }

    @Test
    void adjacentRangesOfOneArtifactMerge() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(6, 1, 6, 1), new Hunk(7, 1, 7, 2));

        assertThat(mapping.seeds()).containsExactly(Map.entry(A, List.of(range("HEAD", 6, 8))));
    }

    @Test
    void separateRangesOfOneArtifactStayInLineOrder() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(10, 1, 10, 1), new Hunk(12, 1, 12, 1));

        assertThat(mapping.seeds().get(B)).containsExactly(range("HEAD", 10, 10), range("HEAD", 12, 12));
    }

    private static HunkSeedMapper.Mapping map(String side, Hunk... hunks) {
        return HunkSeedMapper.map(PATH, side, List.of(hunks), 20, SPANS, TYPES::contains);
    }

    private static SeedRange range(String side, int start, int end) {
        return new SeedRange(PATH, side, start, end);
    }
}
