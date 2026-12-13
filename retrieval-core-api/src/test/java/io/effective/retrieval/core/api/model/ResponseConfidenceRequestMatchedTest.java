package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 516 (FR-002, FR-003, TQ-001): the confidence basis of a {@code noExactMatch} page leaves out the
 * graph-expanded rows, and the payload's {@code excludedGraphRows} is the count of rows the basis left out.
 *
 * <p>Each case has one rule deciding the value. Results are compared as whole {@link ResponseConfidence}
 * records.
 */
class ResponseConfidenceRequestMatchedTest {

    private static RankedResult row(String name, MatchPhase phase, Confidence confidence) {
        return new RankedResult("java.class:com.acme." + name, "java.class:com.acme." + name, name,
                "com.acme." + name, phase, 1, 1.0, List.of("name"), "src/" + name + ".java:L1", true,
                "fixture", confidence);
    }

    private static ResponseConfidence of(Confidence highest, Confidence lowest, Map<String, Integer> counts) {
        return new ResponseConfidence(highest, lowest, counts);
    }

    @Test
    void aGraphExactRowNoLongerRaisesTheBasisOfLexicalRows() {
        // The brief's MybatisStorageDaoV2 page: six BM25 HEURISTIC rows and one GRAPH row carrying the hop's EXACT.
        List<RankedResult> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            rows.add(row("Lexical" + i, MatchPhase.BM25, Confidence.HEURISTIC));
        }
        rows.add(row("Expanded", MatchPhase.GRAPH, Confidence.EXACT));

        ResponseConfidence basis = ResponseConfidenceCalculator.fromRequestMatchedRows(rows);

        assertThat(basis).isEqualTo(of(Confidence.HEURISTIC, Confidence.HEURISTIC, Map.of("HEURISTIC", 6)));
        assertThat(ResponseConfidenceCalculator.uncountedRows(rows, basis)).isEqualTo(1);
        // The all-rows value the merge base reports, for contrast.
        assertThat(ResponseConfidenceCalculator.fromRankedResults(rows)).isEqualTo(
                of(Confidence.EXACT, Confidence.HEURISTIC, Map.of("EXACT", 1, "HEURISTIC", 6)));
    }

    @Test
    void aPageOfGraphRowsOnlyHasTheNeutralBasisAndEveryRowUncounted() {
        List<RankedResult> rows = List.of(
                row("ExpandedA", MatchPhase.GRAPH, Confidence.EXACT),
                row("ExpandedB", MatchPhase.GRAPH, Confidence.INFERRED));

        ResponseConfidence basis = ResponseConfidenceCalculator.fromRequestMatchedRows(rows);

        assertThat(basis).isEqualTo(ResponseConfidence.neutral());
        assertThat(ResponseConfidenceCalculator.uncountedRows(rows, basis)).isEqualTo(2);
    }

    @Test
    void anEmptyPageHasTheNeutralBasisAndNothingUncounted() {
        ResponseConfidence basis = ResponseConfidenceCalculator.fromRequestMatchedRows(List.of());

        assertThat(basis).isEqualTo(ResponseConfidence.neutral());
        assertThat(ResponseConfidenceCalculator.uncountedRows(List.of(), basis)).isZero();
        assertThat(ResponseConfidenceCalculator.fromRequestMatchedRows(null)).isEqualTo(ResponseConfidence.neutral());
        assertThat(ResponseConfidenceCalculator.uncountedRows(null, ResponseConfidence.neutral())).isZero();
    }

    @Test
    void withoutGraphRowsTheBasisIsTheAllRowsValue() {
        List<RankedResult> rows = List.of(
                row("Bm25", MatchPhase.BM25, Confidence.HEURISTIC),
                row("Inferred", MatchPhase.BM25, Confidence.INFERRED));

        ResponseConfidence basis = ResponseConfidenceCalculator.fromRequestMatchedRows(rows);

        assertThat(basis).isEqualTo(ResponseConfidenceCalculator.fromRankedResults(rows))
                .isEqualTo(of(Confidence.INFERRED, Confidence.HEURISTIC, Map.of("INFERRED", 1, "HEURISTIC", 1)));
        assertThat(ResponseConfidenceCalculator.uncountedRows(rows, basis)).isZero();
    }

    @Test
    void aContentRowStaysInTheBasisAndCanMakeItExact() {
        // CONTENT is a deterministic match of the request against a content value (spec gate r1 Important 3).
        List<RankedResult> rows = List.of(
                row("Content", MatchPhase.CONTENT, Confidence.EXACT),
                row("Bm25", MatchPhase.BM25, Confidence.HEURISTIC),
                row("Expanded", MatchPhase.GRAPH, Confidence.INFERRED));

        ResponseConfidence basis = ResponseConfidenceCalculator.fromRequestMatchedRows(rows);

        assertThat(basis).isEqualTo(of(Confidence.EXACT, Confidence.HEURISTIC, Map.of("EXACT", 1, "HEURISTIC", 1)));
        assertThat(ResponseConfidenceCalculator.uncountedRows(rows, basis)).isEqualTo(1);
    }

    @Test
    void everyPhaseOtherThanGraphStaysInTheBasis() {
        List<RankedResult> rows = new ArrayList<>();
        for (MatchPhase phase : MatchPhase.values()) {
            rows.add(row("Phase" + phase.name(), phase, Confidence.MANUAL));
        }

        ResponseConfidence basis = ResponseConfidenceCalculator.fromRequestMatchedRows(rows);

        int requestMatched = MatchPhase.values().length - 1;
        assertThat(basis).isEqualTo(of(Confidence.MANUAL, Confidence.MANUAL, Map.of("MANUAL", requestMatched)));
        assertThat(ResponseConfidenceCalculator.uncountedRows(rows, basis)).isEqualTo(1);
    }

    @Test
    void theAllRowsValueLeavesNothingUncountedEvenWithGraphRows() {
        // The disclosure is the difference, so a page whose confidence covers every row (every unmarked page)
        // can never carry the key, whatever its phases.
        List<RankedResult> rows = List.of(
                row("Identity", MatchPhase.EXACT, Confidence.EXACT),
                row("Expanded", MatchPhase.GRAPH, Confidence.EXACT),
                row("Bm25", MatchPhase.BM25, Confidence.HEURISTIC));

        assertThat(ResponseConfidenceCalculator.uncountedRows(rows, ResponseConfidenceCalculator.fromRankedResults(rows)))
                .isZero();
        assertThat(ResponseConfidenceCalculator.uncountedRows(rows, null)).as("no confidence counts nothing")
                .isZero();
    }
}
