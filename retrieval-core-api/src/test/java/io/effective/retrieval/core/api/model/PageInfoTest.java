package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Feature 083 (T001 / FR-001, FR-008): {@link PageInfo} is the canonical bounded-collection envelope
 * fragment. The record validates only NUMERIC structural invariants
 * ({@code 0 ≤ returned ≤ total}, {@code 0 ≤ omittedCount ≤ total}, all counts and the two estimates
 * non-negative). It does NOT hard-code {@code omittedCount == total − returned} (the shaping service
 * supplies the tool-class value) and does NOT enforce {@code hasMore ⇒ cursor != null} (the
 * follow-up-paginated tools have {@code hasMore=true} with a null cursor — D-impl-1).
 */
class PageInfoTest {

    @Test
    void exactConstructionExposesEveryComponentVerbatim() {
        PageInfo info = new PageInfo(25, 20, true, 5, "cursor-token", 1024, 256);

        assertThat(info.total()).isEqualTo(25);
        assertThat(info.returned()).isEqualTo(20);
        assertThat(info.hasMore()).isTrue();
        assertThat(info.omittedCount()).isEqualTo(5);
        assertThat(info.cursor()).isEqualTo("cursor-token");
        assertThat(info.byteEstimate()).isEqualTo(1024);
        assertThat(info.tokenEstimate()).isEqualTo(256);
    }

    @Test
    void emptyEnvelopeIsAWellFormedZeroPage() {
        PageInfo empty = new PageInfo(0, 0, false, 0, null, 2, 1);

        assertThat(empty.total()).isZero();
        assertThat(empty.returned()).isZero();
        assertThat(empty.hasMore()).isFalse();
        assertThat(empty.omittedCount()).isZero();
        assertThat(empty.cursor()).isNull();
        assertThat(empty.byteEstimate()).isEqualTo(2);
        assertThat(empty.tokenEstimate()).isEqualTo(1);
    }

    @Test
    void offsetCursorToolMayReportOmittedCountThatIsNotTotalMinusReturned() {
        // TG1: an oversized FIRST item is permanently skipped, so returned=0 while the cursor-reachable
        // remainder (omittedCount = total − nextOffset) is 9, NOT total − returned (= 10). The record
        // must accept this because it does NOT hard-code the subtraction.
        PageInfo skip = new PageInfo(10, 0, true, 9, "cursor", 2, 1);

        assertThat(skip.returned()).isZero();
        assertThat(skip.omittedCount()).isEqualTo(9);
        assertThat(skip.total() - skip.returned()).isEqualTo(10);
        assertThat(skip.omittedCount()).isNotEqualTo(skip.total() - skip.returned());
    }

    @Test
    void followupPaginatedToolMayHaveMoreWithNullCursor() {
        // D-impl-1: get_test_coverage / search_source page via follow-up handles, so a valid
        // hasMore=true page carries a null cursor. The record must NOT reject this.
        PageInfo followup = new PageInfo(150, 100, true, 50, null, 4096, 1024);

        assertThat(followup.hasMore()).isTrue();
        assertThat(followup.cursor()).isNull();
        assertThat(followup.omittedCount()).isEqualTo(50);
    }

    @Test
    void cursorTokenIsTrimmedAndBlankBecomesNull() {
        assertThat(new PageInfo(1, 1, false, 0, "  tok  ", 2, 1).cursor()).isEqualTo("tok");
        assertThat(new PageInfo(1, 1, false, 0, "   ", 2, 1).cursor()).isNull();
        assertThat(new PageInfo(1, 1, false, 0, "", 2, 1).cursor()).isNull();
    }

    @Test
    void negativeTotalIsRejected() {
        assertThatThrownBy(() -> new PageInfo(-1, 0, false, 0, null, 2, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("total");
    }

    @Test
    void negativeReturnedIsRejected() {
        assertThatThrownBy(() -> new PageInfo(5, -1, false, 0, null, 2, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("returned");
    }

    @Test
    void returnedGreaterThanTotalIsRejected() {
        assertThatThrownBy(() -> new PageInfo(3, 4, false, 0, null, 2, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("returned");
    }

    @Test
    void negativeOmittedCountIsRejected() {
        assertThatThrownBy(() -> new PageInfo(5, 2, true, -1, "c", 2, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("omittedCount");
    }

    @Test
    void omittedCountGreaterThanTotalIsRejected() {
        assertThatThrownBy(() -> new PageInfo(5, 2, true, 6, "c", 2, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("omittedCount");
    }

    @Test
    void negativeByteEstimateIsRejected() {
        assertThatThrownBy(() -> new PageInfo(1, 1, false, 0, null, -1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("byteEstimate");
    }

    @Test
    void negativeTokenEstimateIsRejected() {
        assertThatThrownBy(() -> new PageInfo(1, 1, false, 0, null, 4, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tokenEstimate");
    }
}
