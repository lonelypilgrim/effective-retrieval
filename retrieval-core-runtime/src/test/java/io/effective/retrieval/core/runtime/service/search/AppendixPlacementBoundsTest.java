package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.appendix;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ids;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.lexical;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 310 (T007, T009) — the FR-015c effective-parameter reduction, and the case that separates
 * the EFFECTIVE offset from the CONFIGURED one.
 *
 * <p>{@link #boundaryIsTheEffectiveOffsetNotTheConfiguredOne()} is the test the plan gate demanded:
 * FR-010 was originally written against the configured offset, which disagrees with the merge rule
 * on every input where reduction bites. A test written against {@code OFFSET} rather than
 * {@code effectiveOffset} fails here — that is the point.
 */
class AppendixPlacementBoundsTest {

    // ------------------------------------------------------- reduction: budget shrinks LAST

    @Test
    void offsetAbsorbsTheReductionBeforeBudgetDoes() {
        // OFFSET 10 + BUDGET 10 = 20 > maxResults 12 -> budget stays 10, offset drops to 2.
        ReservedBudgetPlacement placement = new ReservedBudgetPlacement(10, 10);

        assertThat(placement.effectiveBudget(12)).isEqualTo(10);
        assertThat(placement.effectiveOffset(12)).isEqualTo(2);
    }

    @Test
    void budgetShrinksOnlyWhenTheWindowCannotHoldIt() {
        ReservedBudgetPlacement placement = new ReservedBudgetPlacement(10, 10);

        // maxResults 5 -> budget capped at maxResults-1 = 4, offset then 1.
        assertThat(placement.effectiveBudget(5)).isEqualTo(4);
        assertThat(placement.effectiveOffset(5)).isEqualTo(1);
    }

    @Test
    void postConditionsHoldAcrossTheWholeWindowRange() {
        ReservedBudgetPlacement placement = new ReservedBudgetPlacement(10, 10);

        for (int maxResults = 1; maxResults <= 60; maxResults++) {
            int budget = placement.effectiveBudget(maxResults);
            int offset = placement.effectiveOffset(maxResults);
            assertThat(offset + budget)
                    .as("offset + budget <= maxResults at maxResults=%d", maxResults)
                    .isLessThanOrEqualTo(maxResults);
            if (maxResults >= 2) {
                assertThat(budget)
                        .as("budget < maxResults at maxResults=%d", maxResults)
                        .isLessThan(maxResults);
            }
            assertThat(budget).isGreaterThanOrEqualTo(0);
            assertThat(offset).isGreaterThanOrEqualTo(0);
        }
    }

    // ------------------------------------------------------- maxResults == 1

    @Test
    void singleSlotStaysLexicalWhenLexicalIsNonEmpty() {
        ReservedBudgetPlacement placement = new ReservedBudgetPlacement(10, 10);
        assertThat(placement.effectiveBudget(1)).isZero();

        List<RankedResult> placed = placement.place(lexical(173), appendix(25, 173), 1);

        assertThat(placed.get(0).artifactId()).isEqualTo("L1");
    }

    @Test
    void singleSlotGoesToTheAppendixWhenLexicalIsEmpty() {
        List<RankedResult> placed =
                new ReservedBudgetPlacement(10, 10).place(List.of(), appendix(6, 0), 1);

        assertThat(placed.get(0).artifactId()).isEqualTo("A1");
    }

    // ------------------------------------------------------- effective vs configured offset

    @Test
    void boundaryIsTheEffectiveOffsetNotTheConfiguredOne() {
        // OFFSET=5, BUDGET=5, maxResults=6 -> effectiveBudget 5, effectiveOffset 1.
        ReservedBudgetPlacement placement = new ReservedBudgetPlacement(5, 5);
        assertThat(placement.effectiveOffset(6)).isEqualTo(1);

        // |L| = 3 sits BETWEEN effectiveOffset (1) and the configured OFFSET (5).
        // Read against the configured offset this would be a no-op. It is not.
        List<RankedResult> lexicalRows = lexical(3);
        List<RankedResult> appendixRows = appendix(4, 3);

        List<RankedResult> placed = placement.place(lexicalRows, appendixRows, 6);

        assertThat(ids(placed)).containsExactly("L1", "A1", "A2", "A3", "A4", "L2", "L3");
        assertThat(ids(placed))
                .isNotEqualTo(ids(new TrailingPlacement().place(lexicalRows, appendixRows, 6)));
    }

    @Test
    void reductionStillDegeneratesToTrailingBelowTheEffectiveOffset() {
        ReservedBudgetPlacement placement = new ReservedBudgetPlacement(5, 5);
        List<RankedResult> lexicalRows = lexical(1);   // 1 <= effectiveOffset 1
        List<RankedResult> appendixRows = appendix(4, 1);

        assertThat(ids(placement.place(lexicalRows, appendixRows, 6)))
                .isEqualTo(ids(new TrailingPlacement().place(lexicalRows, appendixRows, 6)));
    }

    // ------------------------------------------------------- the shipped constants

    @Test
    void shippedConstantsSatisfyTheBoundAtTheDefaultWindow() {
        // RetrievalControls.defaults() serves 20 rows.
        ReservedBudgetPlacement shipped = new ReservedBudgetPlacement();

        assertThat(ReservedBudgetPlacement.OFFSET + ReservedBudgetPlacement.BUDGET)
                .isLessThanOrEqualTo(20);
        assertThat(shipped.effectiveOffset(20)).isEqualTo(ReservedBudgetPlacement.OFFSET);
        assertThat(shipped.effectiveBudget(20)).isEqualTo(ReservedBudgetPlacement.BUDGET);
    }
}
