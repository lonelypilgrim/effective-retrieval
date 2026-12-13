package io.effective.retrieval.core.runtime.trace;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 — direct unit tests for the segment pager math (research.md Q2): a page draws up to
 * maxResults across ordered segments, the continuation resumes exactly at the next position with no
 * re-emit, and omittedCount follows the 083 {@code total - nextOffset} rule. These pin the paging
 * arithmetic independently of the read-models.
 */
class TraceSegmentPagerTest {

    @Test
    void singleSegmentPageStopsInsideTheSegmentAndReportsRemainder() {
        TraceSegmentPager.Page page = TraceSegmentPager.page(List.of(25), 0, 0, 10, "gen", 100);

        assertThat(page.includedIndexesPerSegment().get(0)).hasSize(10);
        assertThat(page.includedIndexesPerSegment().get(0)).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
        assertThat(page.truncated()).isTrue();
        assertThat(page.continuation()).isNotNull();
        assertThat(page.pageInfo().total()).isEqualTo(25);
        assertThat(page.pageInfo().returned()).isEqualTo(10);
        assertThat(page.pageInfo().omittedCount()).isEqualTo(15);
    }

    @Test
    void resumingAtAnOffsetContinuesExactlyThereWithNoOverlap() {
        TraceSegmentPager.Page page = TraceSegmentPager.page(List.of(25), 0, 10, 10, "gen", 100);
        assertThat(page.includedIndexesPerSegment().get(0)).containsExactly(10, 11, 12, 13, 14, 15, 16, 17,
                18, 19);
        assertThat(page.pageInfo().omittedCount()).isEqualTo(5);
    }

    @Test
    void pageRollsAcrossSegmentBoundaryWithoutDuplicatesOrOmissions() {
        // Segments of sizes [3, 4]; a page of 5 starting at (0,0) takes all of segment 0 then 2 of segment 1.
        TraceSegmentPager.Page page = TraceSegmentPager.page(List.of(3, 4), 0, 0, 5, "gen", 100);
        assertThat(page.includedIndexesPerSegment().get(0)).containsExactly(0, 1, 2);
        assertThat(page.includedIndexesPerSegment().get(1)).containsExactly(0, 1);
        assertThat(page.truncated()).isTrue();
        // The continuation resumes at segment 1, offset 2.
        TraceSegmentCursor cursor = TraceSegmentCursorCodec.decode(page.continuation().cursor()).orElseThrow();
        assertThat(cursor.segment()).isEqualTo(1);
        assertThat(cursor.offset()).isEqualTo(2);
    }

    @Test
    void exhaustivePageHasNoContinuationAndIsNotTruncated() {
        TraceSegmentPager.Page page = TraceSegmentPager.page(List.of(2, 1), 0, 0, 10, "gen", 100);
        assertThat(page.includedIndexesPerSegment().get(0)).containsExactly(0, 1);
        assertThat(page.includedIndexesPerSegment().get(1)).containsExactly(0);
        assertThat(page.truncated()).isFalse();
        assertThat(page.continuation()).isNull();
        assertThat(page.pageInfo().hasMore()).isFalse();
        assertThat(page.pageInfo().omittedCount()).isEqualTo(0);
    }

    @Test
    void emptySegmentsYieldAnEmptyExhaustedPage() {
        TraceSegmentPager.Page page = TraceSegmentPager.page(List.of(0, 0, 0), 0, 0, 10, "gen", 0);
        assertThat(page.pageInfo().total()).isZero();
        assertThat(page.pageInfo().returned()).isZero();
        assertThat(page.truncated()).isFalse();
        assertThat(page.continuation()).isNull();
    }

    @Test
    void pageFilledExactlyAtSegmentBoundaryReportsMoreWhenLaterSegmentsRemain() {
        // sizes [5, 3], page of 5 starting at 0 exactly empties segment 0; segment 1 still has items.
        TraceSegmentPager.Page page = TraceSegmentPager.page(List.of(5, 3), 0, 0, 5, "gen", 100);
        assertThat(page.includedIndexesPerSegment().get(0)).hasSize(5);
        assertThat(page.includedIndexesPerSegment().get(1)).isEmpty();
        assertThat(page.truncated()).isTrue();
        TraceSegmentCursor cursor = TraceSegmentCursorCodec.decode(page.continuation().cursor()).orElseThrow();
        assertThat(cursor.segment()).isEqualTo(1);
        assertThat(cursor.offset()).isEqualTo(0);
    }
}
