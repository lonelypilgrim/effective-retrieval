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
 * Feature 531 (FR-014, plan D6): the edges of hunk-to-span mapping that {@link HunkSeedMapperTest} leaves open: tied
 * innermost spans under a zero-width point, file-start and file-end points, empty files, and how seed and unmapped
 * ranges merge.
 *
 * <pre>
 *   1 package p;          (no span)
 *   2 import q.Y;         (no span)
 *   3 class K {           K 3..12 (declares members)
 *   4   int f;            (K only)
 *   5   void m() {        M 5..10
 *   6     a(() -> {       I1 6..7 and I2 6..7 (a tie; I2 declares members)
 *   7     });
 *   8     c();
 *   9     d();
 *  10   }
 *  11
 *  12 }
 * </pre>
 */
class HunkSeedMapperEdgeTest {

    private static final String PATH = "src/p/K.java";
    private static final String K = "java.class:p.K";
    private static final String M = "java.method:p.K#m()";
    private static final String I1 = "java.lambda:p.K#m()$1";
    private static final String I2 = "java.class:p.K$2";
    private static final List<Span> SPANS = List.of(new Span(I1, 6, 7), new Span(I2, 6, 7), new Span(M, 5, 10),
            new Span(K, 3, 12));
    private static final Set<String> DECLARING = Set.of(K, I2);
    private static final String NO_SPAN = "NO_ARTIFACT_SPAN";
    private static final String TYPE_BODY = "POINT_IN_TYPE_BODY";

    @Test
    void aPointInATieSeedsOnlyTheTiedArtifactsThatDeclareNoMembers() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(7, 1, 6, 0));

        assertThat(mapping.seeds()).containsExactly(Map.entry(I1, List.of(range("HEAD", 6, 6))));
        assertThat(mapping.unmapped()).isEmpty();
    }

    @Test
    void aPointInATieWhoseArtifactsAllDeclareMembersNamesTheFirstTiedSpan() {
        HunkSeedMapper.Mapping mapping = HunkSeedMapper.map(PATH, "HEAD", List.of(new Hunk(7, 1, 6, 0)), 12, SPANS,
                Set.of(K, I1, I2)::contains);

        assertThat(mapping.seeds()).isEmpty();
        assertThat(mapping.unmapped()).containsExactly(new UnmappedRegion(PATH, "HEAD", 6, 6, TYPE_BODY, I1));
    }

    @Test
    void aPointWhoseNeighboursLeaveTheTieSeedsTheEnclosingMethod() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(8, 1, 7, 0));

        assertThat(mapping.seeds()).containsExactly(Map.entry(M, List.of(range("HEAD", 7, 7))));
    }

    @Test
    void oneHunkSeedsTheInnermostSpanOfEachLineNotOfTheWholeHunk() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(6, 3, 6, 3));

        assertThat(mapping.seeds()).containsExactly(
                Map.entry(I2, List.of(range("HEAD", 6, 7))),
                Map.entry(I1, List.of(range("HEAD", 6, 7))),
                Map.entry(M, List.of(range("HEAD", 8, 8))));
    }

    @Test
    void aDeletionHunkIsChangedLinesOnTheBaseSideAndAPointOnTheHeadSide() {
        Hunk deletion = new Hunk(8, 2, 7, 0);

        assertThat(map("BASE", deletion).seeds()).containsExactly(Map.entry(M, List.of(range("BASE", 8, 9))));
        assertThat(map("HEAD", deletion).seeds()).containsExactly(Map.entry(M, List.of(range("HEAD", 7, 7))));
    }

    @Test
    void aChangedLineInATypeBodySeedsTheTypeWhileAPointThereDoesNot() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(1, 2, 1, 2), new Hunk(4, 1, 3, 0),
                new Hunk(11, 1, 11, 1));

        assertThat(mapping.seeds()).containsExactly(Map.entry(K, List.of(range("HEAD", 11, 11))));
        assertThat(mapping.unmapped()).containsExactly(
                new UnmappedRegion(PATH, "HEAD", 1, 2, NO_SPAN, null),
                new UnmappedRegion(PATH, "HEAD", 3, 3, TYPE_BODY, K));
    }

    @Test
    void anInsertionAfterTheLastLineHasOnlyThatLineAsItsNeighbour() {
        List<Span> spans = List.of(new Span(M, 5, 10), new Span(K, 1, 10));

        HunkSeedMapper.Mapping mapping = HunkSeedMapper.map(PATH, "BASE", List.of(new Hunk(10, 0, 11, 2)), 10, spans,
                DECLARING::contains);

        assertThat(mapping.seeds()).containsExactly(Map.entry(M, List.of(range("BASE", 10, 10))));
        assertThat(mapping.unmapped()).isEmpty();
    }

    @Test
    void theSameInsertionBeforeAFurtherLineReadsBothNeighbours() {
        List<Span> spans = List.of(new Span(M, 5, 10), new Span(K, 1, 11));

        HunkSeedMapper.Mapping mapping = HunkSeedMapper.map(PATH, "BASE", List.of(new Hunk(10, 0, 11, 2)), 11, spans,
                DECLARING::contains);

        assertThat(mapping.seeds()).isEmpty();
        assertThat(mapping.unmapped()).containsExactly(new UnmappedRegion(PATH, "BASE", 10, 10, TYPE_BODY, K));
    }

    @Test
    void anInsertionBeforeTheFirstLineAnchorsOnLineOne() {
        HunkSeedMapper.Mapping mapping = map("BASE", new Hunk(0, 0, 1, 3));

        assertThat(mapping.seeds()).isEmpty();
        assertThat(mapping.unmapped()).containsExactly(new UnmappedRegion(PATH, "BASE", 1, 1, NO_SPAN, null));
    }

    @Test
    void anInsertionIntoAnEmptyFileIsUnmappedEvenUnderAStaleSpan() {
        HunkSeedMapper.Mapping mapping = HunkSeedMapper.map(PATH, "BASE", List.of(new Hunk(0, 0, 1, 5)), 0,
                List.of(new Span(M, 1, 3)), id -> false);

        assertThat(mapping.seeds()).isEmpty();
        assertThat(mapping.unmapped()).containsExactly(new UnmappedRegion(PATH, "BASE", 1, 1, NO_SPAN, null));
    }

    @Test
    void aPointOutsideEverySpanMergesWithTheNextUnmappedLine() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(2, 1, 1, 0), new Hunk(3, 1, 2, 1));

        assertThat(mapping.seeds()).isEmpty();
        assertThat(mapping.unmapped()).containsExactly(new UnmappedRegion(PATH, "HEAD", 1, 2, NO_SPAN, null));
    }

    @Test
    void aPointSeedTouchingAChangedLineSeedMergesIntoOneRange() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(8, 1, 8, 1), new Hunk(10, 1, 9, 0));

        assertThat(mapping.seeds()).containsExactly(Map.entry(M, List.of(range("HEAD", 8, 9))));
    }

    @Test
    void aPointAnchoredOnAnAlreadySeededLineAddsNoRange() {
        HunkSeedMapper.Mapping mapping = map("HEAD", new Hunk(8, 1, 8, 1), new Hunk(9, 1, 8, 0));

        assertThat(mapping.seeds()).containsExactly(Map.entry(M, List.of(range("HEAD", 8, 8))));
    }

    @Test
    void unmappedLinesOneLineApartStayTwoRegions() {
        List<Span> spans = List.of(new Span(M, 2, 2));

        HunkSeedMapper.Mapping mapping = HunkSeedMapper.map(PATH, "HEAD", List.of(new Hunk(1, 3, 1, 3)), 3, spans,
                id -> false);

        assertThat(mapping.seeds()).containsExactly(Map.entry(M, List.of(range("HEAD", 2, 2))));
        assertThat(mapping.unmapped()).containsExactly(
                new UnmappedRegion(PATH, "HEAD", 1, 1, NO_SPAN, null),
                new UnmappedRegion(PATH, "HEAD", 3, 3, NO_SPAN, null));
    }

    private static HunkSeedMapper.Mapping map(String side, Hunk... hunks) {
        return HunkSeedMapper.map(PATH, side, List.of(hunks), 12, SPANS, DECLARING::contains);
    }

    private static SeedRange range(String side, int start, int end) {
        return new SeedRange(PATH, side, start, end);
    }
}
