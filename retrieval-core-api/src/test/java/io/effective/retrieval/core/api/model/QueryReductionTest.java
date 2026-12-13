package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;

/**
 * Feature 384 (T004): one test per {@link QueryReduction} invariant, each asserting the exact
 * exception and message on its violation — plus the case the obvious-but-wrong invariant would
 * have rejected.
 */
class QueryReductionTest {

    private static final int OVER = QueryGuardBounds.THRESHOLD + 1;

    private static QueryReduction valid() {
        return new QueryReduction(QueryGuardBounds.MODE_AUTO, QueryGuardBounds.REASON_EXTRACTED,
                "OrderService placeOrder", 4740, 12);
    }

    @Test
    void acceptsAWellFormedReduction() {
        QueryReduction r = valid();
        assertThat(r.mode()).isEqualTo("auto");
        assertThat(r.reason()).isEqualTo("extracted");
        assertThat(r.executedQuery()).isEqualTo("OrderService placeOrder");
        assertThat(r.originalLength()).isEqualTo(4740);
        assertThat(r.extractedTermCount()).isEqualTo(12);
    }

    @Test
    void rejectsABlankExecutedQuery() {
        assertThatThrownBy(() -> new QueryReduction("auto", "extracted", "   ", OVER, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("executedQuery must not be blank");
    }

    @Test
    void rejectsAnExecutedQueryOverTheOutputCap() {
        String tooLong = "x".repeat(QueryGuardBounds.OUTPUT_CAP + 1);
        assertThatThrownBy(() -> new QueryReduction("auto", "extracted", tooLong, OVER, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("executedQuery exceeds OUTPUT_CAP: " + (QueryGuardBounds.OUTPUT_CAP + 1)
                        + " > " + QueryGuardBounds.OUTPUT_CAP);
    }

    @Test
    void countsTheOutputCapInCodePointsNotUtf16Units() {
        // OUTPUT_CAP supplementary-plane characters are 2*OUTPUT_CAP UTF-16 units but exactly
        // OUTPUT_CAP code points. A String.length() implementation rejects this; the contract accepts it.
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < QueryGuardBounds.OUTPUT_CAP; i++) {
            b.appendCodePoint(0x1D400);
        }
        String atCapInCodePoints = b.toString();
        assertThat(atCapInCodePoints.length()).isEqualTo(2 * QueryGuardBounds.OUTPUT_CAP);
        assertThatCode(() -> new QueryReduction("auto", "extracted", atCapInCodePoints, OVER, 1))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAReductionThatCouldNotHaveHappened() {
        assertThatThrownBy(() -> new QueryReduction("auto", "extracted", "q",
                QueryGuardBounds.THRESHOLD, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a reduction cannot exist at or below THRESHOLD: "
                        + QueryGuardBounds.THRESHOLD);
    }

    @Test
    void rejectsAnUnknownReason() {
        assertThatThrownBy(() -> new QueryReduction("auto", "head_fallback", "q", OVER, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unknown reason: head_fallback");
    }

    @Test
    void rejectsABlankFallbackThatClaimsExtractedTerms() {
        assertThatThrownBy(() -> new QueryReduction("auto", "blank_fallback", "q", OVER, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("blank_fallback implies zero extracted terms, got 5");
    }

    @Test
    void rejectsAModeUnderWhichAReductionCannotHaveHappened() {
        // `verbatim` never reduces, so a reduction claiming it is a contradiction on the wire.
        assertThatThrownBy(() -> new QueryReduction("verbatim", "extracted", "q", OVER, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a reduction can only occur under mode auto, got: verbatim");
        assertThatThrownBy(() -> new QueryReduction("banana", "extracted", "q", OVER, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a reduction can only occur under mode auto, got: banana");
    }

    @Test
    void rejectsANegativeTermCount() {
        assertThatThrownBy(() -> new QueryReduction("auto", "extracted", "q", OVER, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("extractedTermCount must not be negative");
    }

    @Test
    void acceptsAnExtractedReductionWithZeroTerms() {
        // THE CASE THE BICONDITIONAL WOULD HAVE REJECTED. A titled prose-only report reduces to its
        // first line with no identifiers at all: reason is `extracted` because the assembled query
        // was not blank, and the term count is legitimately zero. If this record enforced
        // `blank_fallback <=> termCount == 0` in both directions, that state would be unconstructible
        // and the guard's own negative case would be unreachable.
        assertThatCode(() -> new QueryReduction("auto", "extracted", "the invoice is wrong", OVER, 0))
                .doesNotThrowAnyException();
    }

    @Test
    void acceptsABlankFallbackWithZeroTerms() {
        QueryReduction r = new QueryReduction("auto", "blank_fallback", "head prefix text", OVER, 0);
        assertThat(r.reason()).isEqualTo("blank_fallback");
        assertThat(r.extractedTermCount()).isZero();
    }

    @Test
    void resolvesAnUnknownModeToTheShippedDefaultRatherThanRejecting() {
        assertThat(QueryGuardBounds.resolveMode(null)).isEqualTo("auto");
        assertThat(QueryGuardBounds.resolveMode("")).isEqualTo("auto");
        assertThat(QueryGuardBounds.resolveMode("nonsense")).isEqualTo("auto");
        assertThat(QueryGuardBounds.resolveMode("AUTO")).isEqualTo("auto");
        assertThat(QueryGuardBounds.resolveMode(" verbatim ")).isEqualTo("verbatim");
        assertThat(QueryGuardBounds.resolveMode("VERBATIM")).isEqualTo("verbatim");
    }
}
