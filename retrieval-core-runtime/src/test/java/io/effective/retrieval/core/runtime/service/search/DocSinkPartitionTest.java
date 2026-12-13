package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 506 (FR-002..FR-008, plan D1, T007): the doc-sink step over hand-built ordered lists, so every
 * branch is pinned without an index.
 */
class DocSinkPartitionTest {

    @Test
    void codeRowsMoveAheadOfDocRowsAndEachGroupKeepsItsOrder() {
        List<RankedResult> ordered = List.of(doc("d1", 1), code("c1", 2), doc("d2", 3), code("c2", 4),
                row("p1", 5, "config.property", MatchPhase.BM25));

        DocSinkPartition.Outcome outcome = DocSinkPartition.apply(ordered);

        assertThat(ids(outcome.ordered())).containsExactly("c1", "c2", "p1", "d1", "d2");
        assertThat(outcome.ordered()).extracting(RankedResult::rank).containsExactly(1, 2, 3, 4, 5);
        assertThat(outcome.applied()).isTrue();
        assertThat(outcome.movedCount()).isEqualTo(2);
        assertThat(outcome.docRowCount()).isEqualTo(2);
        assertThat(outcome.firstCodeRankBefore()).isEqualTo(2);
    }

    @Test
    void scoresConfidenceAndPhaseTravelWithTheRowAndOnlyTheRankFollowsThePosition() {
        RankedResult d1 = doc("d1", 1);
        RankedResult c1 = code("c1", 2);

        List<RankedResult> sunk = DocSinkPartition.apply(List.of(d1, c1)).ordered();

        assertThat(sunk.get(0)).isEqualTo(c1.withRank(1));
        assertThat(sunk.get(1)).isEqualTo(d1.withRank(2));
        assertThat(sunk.get(0).score()).isEqualTo(c1.score());
        assertThat(sunk.get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(sunk.get(1).matchPhase()).isEqualTo(MatchPhase.PROBE);
    }

    @Test
    void graphRowsKeepTheirPositionsAndRanksEvenWhenTheyAreDocumentation() {
        List<RankedResult> ordered = List.of(doc("d1", 1), graph("g1", 2, "java.method"), code("c1", 3),
                graph("g2", 4, "doc.section"), doc("d2", 5), code("c2", 6));

        List<RankedResult> sunk = DocSinkPartition.apply(ordered).ordered();

        assertThat(ids(sunk)).containsExactly("c1", "g1", "c2", "g2", "d1", "d2");
        assertThat(sunk.get(1)).isSameAs(ordered.get(1));
        assertThat(sunk.get(3)).isSameAs(ordered.get(3));
        assertThat(sunk).extracting(RankedResult::rank).containsExactly(1, 2, 3, 4, 5, 6);
    }

    @Test
    void aNonContiguousRankSequenceIsKeptPositionForPosition() {
        List<RankedResult> ordered = List.of(doc("d1", 3), code("c1", 7), code("c2", 9));

        List<RankedResult> sunk = DocSinkPartition.apply(ordered).ordered();

        assertThat(ids(sunk)).containsExactly("c1", "c2", "d1");
        assertThat(sunk).extracting(RankedResult::rank).containsExactly(3, 7, 9);
    }

    @Test
    void theLadderIsEvaluatedInOrderAndANotAppliedOutcomeReturnsTheInputItself() {
        List<RankedResult> empty = List.of();
        List<RankedResult> codeOnly = List.of(code("c1", 1), graph("g1", 2, "doc.section"));
        List<RankedResult> docOnly = List.of(doc("d1", 1), doc("d2", 2));
        List<RankedResult> below = List.of(code("c1", 1), code("c2", 2), doc("d1", 3));

        assertThat(outcome(empty).reason()).isEqualTo(DocSinkPartition.Reason.NO_DOC_ROW);
        assertThat(outcome(codeOnly).reason()).as("a GRAPH doc row is not a lexical doc row")
                .isEqualTo(DocSinkPartition.Reason.NO_DOC_ROW);
        assertThat(outcome(docOnly).reason()).isEqualTo(DocSinkPartition.Reason.NO_CODE_ROW);
        assertThat(outcome(below).reason()).isEqualTo(DocSinkPartition.Reason.ALREADY_BELOW);
        for (List<RankedResult> immutable : List.of(empty, codeOnly, docOnly, below)) {
            // A MUTABLE input, as the read model passes: List.copyOf of an immutable list returns that same
            // instance, so an immutable input could not tell identity from a copy (sabotage mutant 5).
            List<RankedResult> input = new java.util.ArrayList<>(immutable);
            DocSinkPartition.Outcome outcome = DocSinkPartition.apply(input);
            assertThat(outcome.applied()).isFalse();
            assertThat(outcome.ordered()).isSameAs(input);
            assertThat(outcome.movedCount()).isZero();
        }
        assertThat(DocSinkPartition.Reason.values()).extracting(DocSinkPartition.Reason::code)
                .containsExactlyElementsOf(SearchDiagnosticCodes.DOC_SINK_NOT_APPLIED_REASONS);
    }

    @Test
    void javadocAndOtherNonDocKindsCountAsCode() {
        List<RankedResult> ordered = List.of(doc("d1", 1), row("j1", 2, "javadoc.method", MatchPhase.BM25),
                row("x1", 3, "docs.page", MatchPhase.BM25), row("n1", 4, null, MatchPhase.BM25));

        DocSinkPartition.Outcome outcome = DocSinkPartition.apply(ordered);

        assertThat(ids(outcome.ordered())).containsExactly("j1", "x1", "n1", "d1");
        assertThat(outcome.movedCount()).isEqualTo(1);
    }

    @Test
    void theHintPayloadsCarryTheQueryReferenceThenTheOutcome() {
        Map<String, Object> queryRef = Map.of("queryRef", "q1");

        assertThat(DocSinkPartition.apply(List.of(doc("d1", 1), doc("d2", 2), code("c1", 3))).hintPayload(queryRef))
                .containsExactly(Map.entry("queryRef", "q1"), Map.entry("movedCount", 2),
                        Map.entry("docRowCount", 2), Map.entry("firstCodeRankBefore", 3));
        assertThat(DocSinkPartition.apply(List.of(code("c1", 1))).hintPayload(queryRef))
                .containsExactly(Map.entry("queryRef", "q1"), Map.entry("reason", "no_doc_row"));
    }

    @Test
    void codesMessagesAndCursorControlsFollowTheOutcome() {
        DocSinkPartition.Outcome applied = DocSinkPartition.apply(List.of(doc("d1", 1), code("c1", 2)));
        DocSinkPartition.Outcome below = DocSinkPartition.apply(List.of(code("c1", 1), doc("d1", 2)));
        RetrievalControls on = RetrievalControls.defaults().withDocSink(true);

        assertThat(applied.diagnosticCode()).isEqualTo("doc_sink.applied");
        assertThat(below.diagnosticCode()).isEqualTo("doc_sink.not_applied");
        assertThat(applied.message()).isEqualTo("docSink moved 1 documentation row(s) below code rows; the first"
                + " code row was lexical position 2 before the sink.");
        assertThat(below.message()).isEqualTo("docSink did not change the order: already_below.");
        assertThat(applied.cursorControls(on).docSink()).isTrue();
        assertThat(below.cursorControls(on)).isEqualTo(RetrievalControls.defaults());
    }

    private static DocSinkPartition.Outcome outcome(List<RankedResult> rows) {
        return DocSinkPartition.apply(rows);
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static RankedResult doc(String id, int rank) {
        return row(id, rank, "doc.section", MatchPhase.PROBE);
    }

    private static RankedResult code(String id, int rank) {
        return row(id, rank, "java.method", MatchPhase.BM25);
    }

    private static RankedResult graph(String id, int rank, String kind) {
        return row(id, rank, kind, MatchPhase.GRAPH);
    }

    private static RankedResult row(String id, int rank, String kind, MatchPhase phase) {
        return new RankedResult(id, id, id, "com.acme." + id, phase, rank, 1.0 / rank, List.of("bodyText"),
                "src/" + id, true, "", Confidence.HEURISTIC, List.of(), kind, null, null, null, null, null,
                List.of(), 0);
    }
}
