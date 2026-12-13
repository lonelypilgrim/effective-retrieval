package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.appendix;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.contiguous;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ids;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.lexical;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ranks;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 310 (T006, T008) — the {@code reserved-budget} merge rule (FR-015b) and the FR-010 no-op
 * boundary.
 *
 * <p>Every assertion here names a FULL expected order, not "a graph row appears somewhere". The
 * spec's RC-005 and TQ-003 both require that: a placement test that only checks presence would pass
 * against a broken permutation.
 */
class ReservedBudgetPlacementTest {

    private final AppendixPlacementStrategy defaults = new ReservedBudgetPlacement();
    private final AppendixPlacementStrategy trailing = new TrailingPlacement();

    @Test
    void nameIsTheContractString() {
        assertThat(defaults.name()).isEqualTo("reserved-budget");
    }

    // ------------------------------------------------------- FR-015b: the full permutation

    @Test
    void servesTheExactFullPermutation_theMoat07Shape() {
        // |L| = 173, |A| = 25, maxResults = 20 -> effectiveOffset 10, effectiveBudget 10.
        List<RankedResult> placed = defaults.place(lexical(173), appendix(25, 173), 20);

        List<String> expected = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {          // L[0:10]
            expected.add("L" + i);
        }
        for (int i = 1; i <= 10; i++) {          // A[0:10] -- inside the 20-row window
            expected.add("A" + i);
        }
        for (int i = 11; i <= 173; i++) {        // L[10:]
            expected.add("L" + i);
        }
        for (int i = 11; i <= 25; i++) {         // A[10:]
            expected.add("A" + i);
        }

        assertThat(ids(placed)).isEqualTo(expected);
        assertThat(ranks(placed)).isEqualTo(contiguous(198));
        // The point of the whole feature: correct rows inside the first window.
        assertThat(placed.get(10).artifactId()).isEqualTo("A1");
        assertThat(placed.get(10).rank()).isEqualTo(11);
        assertThat(placed.get(19).rank()).isEqualTo(20);
    }

    @Test
    void shortAppendixIsFullyReservedAndTheLexicalRemainderFollows() {
        // |L| = 15 > effectiveOffset 10, |A| = 6 < budget -> L[0:10] ++ A ++ L[10:]
        List<RankedResult> placed = defaults.place(lexical(15), appendix(6, 15), 20);

        assertThat(ids(placed)).containsExactly(
                "L1", "L2", "L3", "L4", "L5", "L6", "L7", "L8", "L9", "L10",
                "A1", "A2", "A3", "A4", "A5", "A6",
                "L11", "L12", "L13", "L14", "L15");
        assertThat(ranks(placed)).isEqualTo(contiguous(21));
    }

    // ------------------------------------------------------- FR-010: BOTH sides of the boundary

    @Test
    void noOp_whenLexicalIsNoLongerThanTheEffectiveOffset() {
        List<RankedResult> lexicalRows = lexical(4);   // 4 <= effectiveOffset 10
        List<RankedResult> appendixRows = appendix(6, 4);

        List<RankedResult> placed = defaults.place(lexicalRows, appendixRows, 20);

        assertThat(ids(placed)).isEqualTo(ids(trailing.place(lexicalRows, appendixRows, 20)));
        assertThat(ids(placed)).containsExactly(
                "L1", "L2", "L3", "L4", "A1", "A2", "A3", "A4", "A5", "A6");
    }

    @Test
    void exactlyAtTheBoundaryIsStillANoOp() {
        List<RankedResult> lexicalRows = lexical(10);  // |L| == effectiveOffset
        List<RankedResult> appendixRows = appendix(3, 10);

        assertThat(ids(defaults.place(lexicalRows, appendixRows, 20)))
                .isEqualTo(ids(trailing.place(lexicalRows, appendixRows, 20)));
    }

    @Test
    void oneRowPastTheBoundaryInterleaves_andIsNotTrailing() {
        List<RankedResult> lexicalRows = lexical(11);  // 11 > effectiveOffset 10
        List<RankedResult> appendixRows = appendix(3, 11);

        List<RankedResult> placed = defaults.place(lexicalRows, appendixRows, 20);

        assertThat(ids(placed)).containsExactly(
                "L1", "L2", "L3", "L4", "L5", "L6", "L7", "L8", "L9", "L10",
                "A1", "A2", "A3",
                "L11");
        assertThat(ids(placed)).isNotEqualTo(ids(trailing.place(lexicalRows, appendixRows, 20)));
    }

    @Test
    void interleavesEvenWhenTheLexicalBlockFitsInsideTheWindow() {
        // The boundary is the offset, NOT maxResults: 15 <= maxResults 20 but > effectiveOffset 10.
        List<RankedResult> lexicalRows = lexical(15);
        List<RankedResult> appendixRows = appendix(4, 15);

        assertThat(ids(defaults.place(lexicalRows, appendixRows, 20)))
                .isNotEqualTo(ids(trailing.place(lexicalRows, appendixRows, 20)));
    }
}
