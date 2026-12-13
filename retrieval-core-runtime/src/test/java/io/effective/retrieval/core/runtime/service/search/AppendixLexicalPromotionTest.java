package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * Feature 473 (plan D2, contract D6′ rule 4): the promotion decision as a pure function.
 *
 * <p>Position is the position in the FINAL appendix (`kept`), because that is where
 * {@link ReservedBudgetPlacement#place} cuts at {@code effectiveBudget}. A row dropped earlier never
 * occupies a slot.
 */
class AppendixLexicalPromotionTest {

    private static final Predicate<RankedResult> ALL = row -> true;

    @Test
    void aRowWithNoLexicalCopyIsAlwaysKept() {
        List<RankedResult> appendix = List.of(graph("g1", 0.9), graph("g2", 0.8), graph("g3", 0.7));

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("lexOnly"), 1, ALL);

        assertThat(ids(result.appendix())).containsExactly("g1", "g2", "g3");
        assertThat(result.promotedIds()).isEmpty();
        assertThat(result.appendix()).isEqualTo(appendix);
    }

    @Test
    void aLexicalCopyInsideTheBudgetThatSurvivesIsPromoted() {
        List<RankedResult> appendix = List.of(graph("g1", 0.9), graph("dup", 0.85), graph("g2", 0.8));

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("dup"), 2, ALL);

        assertThat(ids(result.appendix())).containsExactly("g1", "dup", "g2");
        assertThat(result.promotedIds()).containsExactly("dup");
    }

    @Test
    void aLexicalCopyBeyondTheBudgetIsDroppedAndLeavesNoGap() {
        // FR-003 / TQ-001b: dup lands at kept position 2 with budget 2, so it is dropped. g2 then moves up
        // into its slot, so the trailing appendix keeps its relative order.
        List<RankedResult> appendix = List.of(graph("g1", 0.9), graph("g2", 0.88), graph("dup", 0.85),
                graph("g3", 0.8));

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("dup"), 2, ALL);

        assertThat(ids(result.appendix())).containsExactly("g1", "g2", "g3");
        assertThat(result.promotedIds()).isEmpty();
    }

    @Test
    void aDroppedRowDoesNotConsumeABudgetSlot() {
        // dupLate (position 1 among kept, budget 2) is promoted even though dupEarly before it failed the
        // filter: dupEarly was dropped, so it never held a slot.
        List<RankedResult> appendix = List.of(graph("dupEarly", 0.9, Confidence.HEURISTIC),
                graph("g1", 0.88), graph("dupLate", 0.85));
        Predicate<RankedResult> minInferred =
                row -> row.confidence().weight() >= Confidence.INFERRED.weight();

        AppendixLexicalPromotion.Result result = AppendixLexicalPromotion.resolve(appendix,
                lexical("dupEarly", "dupLate"), 2, minInferred);

        assertThat(ids(result.appendix())).containsExactly("g1", "dupLate");
        assertThat(result.promotedIds()).containsExactly("dupLate");
    }

    @Test
    void aLexicalCopyThatFailsThePostFiltersIsDroppedNotPromoted() {
        // FR-002(b): promoting it would remove the lexical copy, and the removal pass would then remove the
        // GRAPH copy too, so the artifact would vanish.
        List<RankedResult> appendix = List.of(graph("dup", 0.9), graph("g1", 0.8));
        Predicate<RankedResult> excludeGraph = row -> row.matchPhase() != MatchPhase.GRAPH;

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("dup"), 10, excludeGraph);

        assertThat(ids(result.appendix())).containsExactly("g1");
        assertThat(result.promotedIds()).isEmpty();
    }

    @Test
    void aNonLexicalRowIsKeptEvenWhenItFailsTheFilters() {
        // The filter decides PROMOTION only; a pure-graph row is removed later by the removal pass exactly
        // as it is today, so resolve must not pre-empt that.
        List<RankedResult> appendix = List.of(graph("g1", 0.9, Confidence.HEURISTIC), graph("dup", 0.85));
        Predicate<RankedResult> minInferred =
                row -> row.confidence().weight() >= Confidence.INFERRED.weight();

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("dup"), 2, minInferred);

        assertThat(ids(result.appendix())).containsExactly("g1", "dup");
        assertThat(result.promotedIds()).containsExactly("dup");
    }

    @Test
    void aZeroBudgetPromotesNothing() {
        // maxResults <= 1 gives effectiveBudget 0: there is no reserved block to promote into.
        List<RankedResult> appendix = List.of(graph("dup", 0.9), graph("g1", 0.8));

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("dup"), 0, ALL);

        assertThat(ids(result.appendix())).containsExactly("g1");
        assertThat(result.promotedIds()).isEmpty();
    }

    @Test
    void emptyInputsAreANoOp() {
        assertThat(AppendixLexicalPromotion.resolve(List.of(), lexical("x"), 10, ALL).appendix()).isEmpty();
        List<RankedResult> appendix = List.of(graph("g1", 0.9));
        AppendixLexicalPromotion.Result noLexical = AppendixLexicalPromotion.resolve(appendix, lexical(), 10, ALL);
        assertThat(noLexical.appendix()).isEqualTo(appendix);
        assertThat(noLexical.promotedIds()).isEmpty();
    }

    @Test
    void severalPromotionsFillTheBudgetInOrderAndTheRestAreDropped() {
        List<RankedResult> appendix = List.of(graph("d1", 0.9), graph("g1", 0.88), graph("d2", 0.86),
                graph("d3", 0.84), graph("g2", 0.82), graph("d4", 0.8));

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("d1", "d2", "d3", "d4"), 3, ALL);

        assertThat(ids(result.appendix())).containsExactly("d1", "g1", "d2", "g2");
        assertThat(result.promotedIds()).containsExactly("d1", "d2");
    }

    @Test
    void theInputRowsAreReturnedUnchangedAndInOrder() {
        RankedResult dup = graph("dup", 0.85);
        List<RankedResult> appendix = List.of(graph("g1", 0.9), dup);

        AppendixLexicalPromotion.Result result =
                AppendixLexicalPromotion.resolve(appendix, lexical("dup"), 5, ALL);

        assertThat(result.appendix().get(1)).isSameAs(dup);
        assertThatThrownBy(() -> result.appendix().add(graph("x", 0.1)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.promotedIds().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aGraphRowThatFailsTheFiltersIsNotPromotedEvenWhenItsLexicalCopyPasses() {
        // FR-002(b), GRAPH half: the removal pass would delete the GRAPH row, so removing the (surviving)
        // lexical copy would erase the artifact.
        List<RankedResult> appendix = List.of(graph("dup", 0.9, Confidence.INFERRED), graph("g1", 0.8));
        Predicate<RankedResult> exactOnly = row -> row.confidence().weight() >= Confidence.EXACT.weight();

        AppendixLexicalPromotion.Result result = AppendixLexicalPromotion.resolve(appendix,
                Map.of("dup", lexicalRow("dup", Confidence.EXACT)), 10, exactOnly);

        assertThat(ids(result.appendix())).containsExactly("g1");
        assertThat(result.promotedIds()).isEmpty();
    }

    @Test
    void aLexicalCopyTheFiltersWouldRemoveBlocksThePromotion() {
        // FR-002(b), lexical half (diff gate r2): without the feature the artifact is served zero times, so
        // promoting its surviving GRAPH row would ADD an artifact. A promotion is a move.
        List<RankedResult> appendix = List.of(graph("dup", 0.9, Confidence.EXACT), graph("g1", 0.8));
        Predicate<RankedResult> exactOnly = row -> row.confidence().weight() >= Confidence.EXACT.weight();

        AppendixLexicalPromotion.Result result = AppendixLexicalPromotion.resolve(appendix,
                Map.of("dup", lexicalRow("dup", Confidence.HEURISTIC)), 10, exactOnly);

        assertThat(ids(result.appendix())).containsExactly("g1");
        assertThat(result.promotedIds()).isEmpty();
    }

    @Test
    void aNegativeBudgetIsRejected() {
        assertThatThrownBy(() -> AppendixLexicalPromotion.resolve(List.of(), lexical(), -1, ALL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Lexical copies (BM25, EXACT, so they pass every predicate these tests use) keyed by id. */
    private static Map<String, RankedResult> lexical(String... ids) {
        Map<String, RankedResult> byId = new LinkedHashMap<>();
        for (String id : ids) {
            byId.put(id, lexicalRow(id, Confidence.EXACT));
        }
        return byId;
    }

    private static RankedResult lexicalRow(String id, Confidence confidence) {
        return new RankedResult(id, id, id, "com.example." + id, MatchPhase.BM25, 1, 0.5, List.of("bodyText"),
                "src/" + id + ".java", true, "", confidence, List.of(), "java.class", null, null, null, null,
                null, List.of(), 0);
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static RankedResult graph(String id, double score) {
        return graph(id, score, Confidence.EXACT);
    }

    private static RankedResult graph(String id, double score, Confidence confidence) {
        return new RankedResult(id, id, id, "com.example." + id, MatchPhase.GRAPH, 1, score, List.of("graph"),
                "src/" + id + ".java", true, "", confidence, List.of(), "java.class", null, null, null, null,
                null, List.of(), 0);
    }
}
