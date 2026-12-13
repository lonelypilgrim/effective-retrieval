package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.merged;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Feature 365 (T065, contract F1 / FR-015) — <b>what the default flip is NOT allowed to move.</b>
 *
 * <p>Feature 365 moves exactly one thing: the name {@code AppendixWindows.get} resolves to. Everything
 * a reader might reasonably suspect had been "tuned along with it" is frozen here, in one place, so a
 * later change that quietly widens a cap or swaps a sibling default cannot hide inside this feature's
 * diff.
 *
 * <p><b>Deliberately not a second copy of {@code AppendixWindowCutTest}.</b> That suite asserts the
 * cut rule's PROPERTIES (prefix, bound, inertness, exhaustion, determinism) and would still pass if
 * both windows were rewritten in a way that preserved the relations between them. This one asserts
 * literal CUT VALUES over a fixed shape table — a golden the two rules cannot be re-derived past — plus
 * the numeric caps and the sibling registry defaults, none of which that suite touches.
 */
class AppendixWindowFlipFreezeTest {

    /**
     * The frozen cut table. Key: {@code shape@offset/maxResults}. Value: {@code [reservedCut, additiveCut]}.
     *
     * <p>Written out rather than computed, because a computed expectation would be the implementation
     * a second time and would move with it.
     */
    private static Map<String, int[]> frozenCuts() {
        Map<String, int[]> table = new LinkedHashMap<>();
        // Purely lexical — the two rules coincide everywhere.
        table.put("LLLLL@0/3", new int[] {3, 3});
        table.put("LLLLL@2/3", new int[] {5, 5});
        table.put("LLLLL@0/9", new int[] {5, 5});
        // Appendix INSIDE the reserved window — the divergence this feature exists for.
        table.put("LALAL@0/3", new int[] {3, 5});
        table.put("LALAL@1/3", new int[] {4, 5});
        table.put("LALAL@0/1", new int[] {1, 1});
        table.put("LALAL@0/2", new int[] {2, 3});
        // Appendix AFTER the reserved cut — no extension (W3).
        table.put("LLLAA@0/3", new int[] {3, 3});
        // Appendix leading the merge — the cut walks past it (W1).
        table.put("AALLL@0/2", new int[] {2, 4});
        // Fewer non-appendix rows than the window — the honest full page (W4).
        table.put("LAAAA@0/3", new int[] {3, 5});
        // A trailing appendix run after the K-th lexical row belongs to the NEXT page (W2).
        table.put("LLAAL@0/2", new int[] {2, 2});
        return table;
    }

    @Test
    @DisplayName("both cut rules reproduce their frozen table, value for value")
    void bothCutRulesReproduceTheirFrozenTable() {
        AppendixWindow reserved = new ReservedWindow();
        AppendixWindow additive = new AdditiveWindow();
        List<String> mismatches = new ArrayList<>();

        // The extent of the table is frozen too. Without this, deleting rows from `frozenCuts()`
        // leaves `mismatches` empty and the assertion below passes over nothing — a falsification
        // step that cannot fail is the false green it exists to prevent (T077).
        assertThat(frozenCuts())
                .as("the frozen cut table itself, so a row cannot be deleted to make this pass")
                .hasSize(11);

        frozenCuts().forEach((key, expected) -> {
            String shape = key.substring(0, key.indexOf('@'));
            int offset = Integer.parseInt(key.substring(key.indexOf('@') + 1, key.indexOf('/')));
            int maxResults = Integer.parseInt(key.substring(key.indexOf('/') + 1));
            List<RankedResult> rows = merged(shape);
            int actualReserved = reserved.cut(rows, offset, maxResults);
            int actualAdditive = additive.cut(rows, offset, maxResults);
            if (actualReserved != expected[0] || actualAdditive != expected[1]) {
                mismatches.add(key + " expected [" + expected[0] + ", " + expected[1] + "] but was ["
                        + actualReserved + ", " + actualAdditive + "]");
            }
        });

        assertThat(mismatches)
                .as("feature 365 moves a DEFAULT NAME, never a cut rule (FR-015)")
                .isEmpty();
    }

    @Test
    @DisplayName("the reserved cut is still literally min(size, offset + maxResults) — the pre-364 expression")
    void theReservedCutIsStillThePreFeatureExpression() {
        // ReservedWindow exists to BE the pre-364 inline expression. Asserted against that expression
        // over a sweep, because the frozen table above samples it and this closes the sampling gap.
        AppendixWindow reserved = new ReservedWindow();
        for (String shape : List.of("LLLLL", "LALAL", "AALLL", "LAAAA", "LLAAL")) {
            List<RankedResult> rows = merged(shape);
            for (int offset = 0; offset <= rows.size() + 1; offset++) {
                for (int maxResults = 0; maxResults <= rows.size() + 1; maxResults++) {
                    int start = Math.min(offset, rows.size());
                    assertThat(reserved.cut(rows, offset, maxResults))
                            .as("%s@%d/%d", shape, offset, maxResults)
                            .isEqualTo(Math.min(rows.size(), start + maxResults));
                }
            }
        }
    }

    @Test
    @DisplayName("across the SAME exhaustive sweep, additive never cuts earlier than reserved")
    void theAdditiveCutNeverPrecedesTheReservedCutAcrossTheSweep() {
        // The frozen table SAMPLES additive at 12 points while the leg above sweeps reserved
        // exhaustively — the final review named that asymmetry. It exists because `ReservedWindow`
        // has a closed form to sweep against and `AdditiveWindow` does not; writing one here would
        // be the implementation a second time, which this file's javadoc refuses.
        //
        // What CAN be swept without a second implementation is the relation between the two, over
        // exactly the sweep the reserved leg already runs. It is the one property the flip is
        // forbidden to break: after the default moves, every caller's page must be a superset of the
        // page it used to get, never a shorter one.
        AppendixWindow reserved = new ReservedWindow();
        AppendixWindow additive = new AdditiveWindow();
        for (String shape : List.of("LLLLL", "LALAL", "AALLL", "LAAAA", "LLAAL")) {
            List<RankedResult> rows = merged(shape);
            for (int offset = 0; offset <= rows.size() + 1; offset++) {
                for (int maxResults = 0; maxResults <= rows.size() + 1; maxResults++) {
                    assertThat(additive.cut(rows, offset, maxResults))
                            .as("%s@%d/%d — additive cut precedes reserved", shape, offset, maxResults)
                            .isGreaterThanOrEqualTo(reserved.cut(rows, offset, maxResults));
                }
            }
        }
    }

    @Nested
    @DisplayName("the appendix bounds — the four numbers that decide how large the extension can get")
    class AppendixBounds {

        @Test
        @DisplayName("MAX_SEEDS, MAX_HOPS, MAX_PER_SEED and MAX_INJECTED are unchanged")
        void theFourExpansionBoundsAreUnchanged() {
            assertThat(GraphExpansionReranker.MAX_SEEDS).isEqualTo(15);
            assertThat(GraphExpansionReranker.MAX_HOPS).isEqualTo(1);
            assertThat(GraphExpansionReranker.MAX_PER_SEED).isEqualTo(5);
            // The one that bounds the flip's cost: rows <= maxResults + MAX_INJECTED (contract F7).
            assertThat(GraphExpansionReranker.MAX_INJECTED).isEqualTo(25);
            assertThat(GraphExpansionReranker.DEFAULT_MIN_EDGE_CONFIDENCE).isEqualTo(0.55);
        }
    }

    @Nested
    @DisplayName("the sibling registries — one default moves, and it is not one of these")
    class SiblingDefaults {

        @Test
        @DisplayName("the merged ORDER default (appendixPlacement) is still reserved-budget")
        void theMergedOrderDefaultIsUnchanged() {
            assertThat(AppendixPlacements.DEFAULT_NAME).isEqualTo("reserved-budget");
            assertThat(AppendixPlacements.resolve(null).name()).isEqualTo("reserved-budget");
        }

        @Test
        @DisplayName("the tie-break default is still subject-coupling")
        void theTieBreakDefaultIsUnchanged() {
            assertThat(TieBreakRules.DEFAULT_NAME).isEqualTo("subject-coupling");
            assertThat(TieBreakRules.resolve(null).name()).isEqualTo("subject-coupling");
        }

        @Test
        @DisplayName("the window registry still holds exactly two windows, in the same order")
        void theWindowRegistryIsUnchanged() {
            // The flip changes which of these two is the default, never the roster or its order.
            assertThat(AppendixWindows.all()).extracting(AppendixWindow::name)
                    .containsExactly("reserved", "additive");
        }
    }

    @Test
    @DisplayName("every OTHER control default is unchanged — enumerated, not sampled")
    void everyOtherControlDefaultIsUnchanged() {
        RetrievalControls defaults = RetrievalControls.defaults();

        assertThat(defaults.minScore()).isEqualTo(0.25);
        assertThat(defaults.maxResults()).isEqualTo(20);
        assertThat(defaults.maxResponseSize()).isEqualTo(32768);
        assertThat(defaults.maxHops()).isEqualTo(8);
        assertThat(defaults.maxDepth()).isEqualTo(8);
        assertThat(defaults.bm25MaxCandidates()).isEqualTo(200);
        assertThat(defaults.includeLowConfidence()).isTrue();
        assertThat(defaults.allowedLinkTypes()).isEmpty();
        assertThat(defaults.intermediateKinds()).isEmpty();
        assertThat(defaults.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(defaults.queryFilters().isEmpty()).isTrue();
        assertThat(defaults.includeFuzzyMatches()).isFalse();
        assertThat(defaults.graphExpand()).isFalse();
        assertThat(defaults.includeLexical()).isFalse();
        assertThat(defaults.minConfidence()).isNull();
        assertThat(defaults.phaseFilter()).isEmpty();
        assertThat(defaults.implExpand()).isFalse();
        assertThat(defaults.recallFloor()).isFalse();
        assertThat(defaults.roleDemote()).isTrue();
        assertThat(defaults.collapseMembers()).isFalse();
        assertThat(defaults.subjectSeed()).isFalse();
        assertThat(defaults.memberSeed()).isFalse();
        assertThat(defaults.appendixPlacement()).isNull();
        assertThat(defaults.tieBreak()).isNull();
        assertThat(defaults.includeMentions()).isFalse();
        assertThat(defaults.includeMay()).isFalse();
        // The RECORD default for the window stays null — the flip moves the RESOLUTION of null, not
        // the field. A non-null default here would put the window into every cursor fingerprint and
        // break FR-009's byte-identical-token rule.
        assertThat(defaults.appendixWindow()).isNull();
    }
}
