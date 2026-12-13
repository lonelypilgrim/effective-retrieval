package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ids;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.merged;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Feature 364 (ROADMAP #90) — the cut rule, asserted as EXACT end indices and EXACT ordered ids.
 *
 * <p>Every assertion here compares a whole ordered list or a precise integer. A "page is at least as
 * long" assertion would pass against a cut that swallowed the entire merged list, which is the
 * failure mode the W2 bound exists to forbid.
 */
class AppendixWindowCutTest {

    private final AppendixWindow reserved = new ReservedWindow();
    private final AppendixWindow additive = new AdditiveWindow();

    /** The page a cut selects, so a case can assert ids rather than an index. */
    private static List<String> page(AppendixWindow window, List<RankedResult> rows, int offset, int k) {
        return ids(rows.subList(Math.min(offset, rows.size()), window.cut(rows, offset, k)));
    }

    @Nested
    @DisplayName("W1 prefix — additive extends the cut and never moves a row before it")
    class W1Prefix {

        @Test
        @DisplayName("the reserved page is a prefix of the additive page, row for row")
        void reservedPageIsAPrefixOfTheAdditivePage() {
            // reserved-budget's shape at K=5 with a 2-row budget: L L L A A | L L
            List<RankedResult> rows = merged("LLLAALLLL");

            assertThat(page(reserved, rows, 0, 5)).containsExactly("L1", "L2", "L3", "A1", "A2");
            assertThat(page(additive, rows, 0, 5))
                    .containsExactly("L1", "L2", "L3", "A1", "A2", "L4", "L5");
        }

        @Test
        @DisplayName("additive never cuts earlier than reserved, across every window width")
        void additiveNeverCutsEarlierThanReserved() {
            List<RankedResult> rows = merged("LALALALAL");
            for (int k = 1; k <= 9; k++) {
                assertThat(additive.cut(rows, 0, k))
                        .as("k=%d", k)
                        .isGreaterThanOrEqualTo(reserved.cut(rows, 0, k));
            }
        }
    }

    @Nested
    @DisplayName("W2 bound — the extension is exactly the appendix rows on the page")
    class W2Bound {

        @Test
        @DisplayName("extension length equals the number of appendix rows in the additive page")
        void extensionEqualsAppendixCount() {
            List<RankedResult> rows = merged("LLLAALLLL");
            int start = 0;
            int end = additive.cut(rows, start, 5);
            long appendixOnPage = rows.subList(start, end).stream()
                    .filter(AppendixWindow::isAppendix)
                    .count();

            assertThat(end - reserved.cut(rows, start, 5)).isEqualTo((int) appendixOnPage).isEqualTo(2);
        }

        @Test
        @DisplayName("a trailing run of appendix rows after the K-th lexical row belongs to the NEXT page")
        void trailingAppendixRunIsNotSwallowed() {
            // L1 A1 L2 A2 A3 A4 A5 — the 2nd (last) lexical row is at index 2, and four appendix
            // rows follow it. The cut must stop at index 3, immediately after that row: the trailing
            // run belongs to the next page. Swallowing it would make the page length depend on what
            // happens to sit after its own last countable row, which is unbounded in principle.
            List<RankedResult> rows = merged("LALAAAA");

            assertThat(additive.cut(rows, 0, 2)).isEqualTo(3);
            assertThat(page(additive, rows, 0, 2)).containsExactly("L1", "A1", "L2");
        }
    }

    @Nested
    @DisplayName("W3 inert — no appendix row before the reserved cut means no change at all")
    class W3Inert {

        @Test
        @DisplayName("a purely lexical merge cuts identically under both windows")
        void purelyLexicalMergeIsIdentical() {
            List<RankedResult> rows = merged("LLLLLLLL");

            assertThat(additive.cut(rows, 0, 5)).isEqualTo(reserved.cut(rows, 0, 5)).isEqualTo(5);
            assertThat(page(additive, rows, 0, 5)).isEqualTo(page(reserved, rows, 0, 5));
        }

        @Test
        @DisplayName("appendix rows beyond the reserved cut do not extend it")
        void appendixAfterTheCutDoesNotExtendIt() {
            // trailing placement's shape: the appendix sits entirely after the lexical block.
            List<RankedResult> rows = merged("LLLLLAAA");

            assertThat(additive.cut(rows, 0, 5)).isEqualTo(reserved.cut(rows, 0, 5)).isEqualTo(5);
        }
    }

    @Nested
    @DisplayName("W4 exhaustion — a short merge is an honest full page, not a failed guarantee")
    class W4Exhaustion {

        @Test
        @DisplayName("both windows stop at the end when the merged list is no longer than K")
        void bothStopAtTheEndWhenMergeIsShorterThanK() {
            List<RankedResult> rows = merged("LAL");

            assertThat(additive.cut(rows, 0, 25)).isEqualTo(reserved.cut(rows, 0, 25)).isEqualTo(3);
        }

        @Test
        @DisplayName("|lexical| < K < |merged| serves the WHOLE merged list, and reserved does not")
        void shortLexicalWithLeftoverAppendixServesTheWholeMerge() {
            // 3 lexical rows, 5 appendix rows, K=4: the cut never reaches 4 non-appendix rows.
            List<RankedResult> rows = merged("LALALAAA");

            assertThat(reserved.cut(rows, 0, 4)).isEqualTo(4);
            assertThat(additive.cut(rows, 0, 4)).isEqualTo(8);
            assertThat(page(additive, rows, 0, 4))
                    .containsExactly("L1", "A1", "L2", "A2", "L3", "A3", "A4", "A5");
        }
    }

    @Nested
    @DisplayName("W5 determinism, and the degenerate inputs a total function must absorb")
    class W5Determinism {

        @Test
        @DisplayName("repeated calls on the same input return the same cut")
        void repeatedCallsAgree() {
            List<RankedResult> rows = merged("LLAALLAA");
            int first = additive.cut(rows, 1, 3);

            assertThat(additive.cut(rows, 1, 3)).isEqualTo(first);
            assertThat(additive.cut(rows, 1, 3)).isEqualTo(first);
        }

        @Test
        @DisplayName("null and empty merges, an over-large offset, and a zero size do not throw")
        void degenerateInputsAreAbsorbed() {
            List<RankedResult> rows = merged("LAL");

            assertThat(additive.cut(null, 0, 5)).isZero();
            assertThat(reserved.cut(null, 0, 5)).isZero();
            assertThat(additive.cut(List.of(), 0, 5)).isZero();
            assertThat(additive.cut(rows, 99, 5)).isEqualTo(3);
            assertThat(additive.cut(rows, 1, 0)).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("the interleaved composition — the cut, not the union, is the oracle")
    class InterleavedComposition {

        @Test
        @DisplayName("L1 A1 L2 A2 L3 at K=3 serves ALL FIVE rows, including A2")
        void interleavedMergeAtKThreeServesA2() {
            // The spec gate's counterexample. A union-shaped implementation ("expansion-off window
            // plus the appendix rows RESERVED placed") serves {L1, A1, L2, L3} and omits A2 — and it
            // passes every test written against today's two orderings, because neither interleaves.
            List<RankedResult> rows = merged("LALAL");

            assertThat(reserved.cut(rows, 0, 3)).isEqualTo(3);
            assertThat(page(reserved, rows, 0, 3)).containsExactly("L1", "A1", "L2");
            assertThat(page(additive, rows, 0, 3)).containsExactly("L1", "A1", "L2", "A2", "L3");
        }
    }

    @Nested
    @DisplayName("the two windows can agree on every page BOUNDARY and still differ at an offset")
    class BoundaryChainIsNotEnough {

        @Test
        @DisplayName("L L A L at K=2: identical boundary chains, different cuts at offset 1")
        void identicalBoundaryChainsHideAnOffsetWhereTheCutsDiffer() {
            // The fresh-Opus review's counterexample against an intermediate cursor predicate that
            // compared the two windows' page-BOUNDARY CHAINS from zero. Both chains are [2, 4] here,
            // so that predicate called the windows equivalent and suppressed the cursor token — while
            // at offset 1 they serve different pages.
            //
            // Offset 1 is reachable: the response-size trimmer can shorten a page, and the cursor
            // advances by rows ACTUALLY SERVED rather than by the boundary the cut chose.
            List<RankedResult> rows = merged("LLAL");

            assertThat(chain(additive, rows, 2)).isEqualTo(chain(reserved, rows, 2))
                    .containsExactly(2, 4);
            assertThat(reserved.cut(rows, 1, 2)).isEqualTo(3);
            assertThat(additive.cut(rows, 1, 2)).isEqualTo(4);
            assertThat(page(additive, rows, 1, 2)).containsExactly("L2", "A1", "L3");
            assertThat(page(reserved, rows, 1, 2)).containsExactly("L2", "A1");
        }

        /** The exclusive end of each successive page, walking from offset 0. */
        private List<Integer> chain(AppendixWindow window, List<RankedResult> rows, int k) {
            List<Integer> out = new java.util.ArrayList<>();
            int offset = 0;
            while (offset < rows.size()) {
                int end = window.cut(rows, offset, k);
                if (end <= offset) {
                    break;
                }
                out.add(end);
                offset = end;
            }
            return out;
        }
    }

    @Nested
    @DisplayName("a non-zero page start — a cut that assumed page one satisfies W1-W5 and still skips")
    class NonZeroOffset {

        @Test
        @DisplayName("the cut is measured from the offset, not from zero")
        void cutIsMeasuredFromTheOffset() {
            List<RankedResult> rows = merged("LALALAL");

            // From index 0, two non-appendix rows land at indices 0 and 2 ⇒ cut 3.
            assertThat(additive.cut(rows, 0, 2)).isEqualTo(3);
            // From index 3, they land at 4 and 6 ⇒ cut 7. A from-zero cut would answer 3 and skip.
            assertThat(additive.cut(rows, 3, 2)).isEqualTo(7);
            assertThat(page(additive, rows, 3, 2)).containsExactly("A2", "L3", "A3", "L4");
        }

        @Test
        @DisplayName("successive pages concatenate to the merged list exactly once, no gap, no duplicate")
        void successivePagesConcatenateExactlyOnce() {
            List<RankedResult> rows = merged("LLAALLAALL");
            List<String> seen = new java.util.ArrayList<>();
            int offset = 0;
            while (offset < rows.size()) {
                int end = additive.cut(rows, offset, 3);
                assertThat(end).as("a cut must advance").isGreaterThan(offset);
                seen.addAll(ids(rows.subList(offset, end)));
                offset = end;
            }

            assertThat(seen).isEqualTo(ids(rows));
        }
    }
}
