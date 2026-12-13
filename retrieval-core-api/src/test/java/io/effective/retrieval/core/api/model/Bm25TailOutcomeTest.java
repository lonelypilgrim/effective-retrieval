package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 508 (FR-003, FR-005, plan D1): the outcome's codes, hint payloads, messages and cursor controls. */
class Bm25TailOutcomeTest {

    private static Map<String, Object> queryRef() {
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("queryTerms", List.of("submit", "refund"));
        return ref;
    }

    @Test
    void appliedCarriesTheCountAfterTheQueryReference() {
        Bm25TailOutcome outcome = Bm25TailOutcome.applied(4);

        assertThat(outcome.applied()).isTrue();
        assertThat(outcome.diagnosticCode()).isEqualTo("bm25_tail.applied");
        assertThat(outcome.hintPayload(queryRef())).containsExactly(
                Map.entry("queryTerms", List.of("submit", "refund")), Map.entry("appendedCount", 4));
        assertThat(outcome.message())
                .isEqualTo("bm25Tail appended 4 full-text row(s) below the multi-token probe rows.");
    }

    @Test
    void notAppliedCarriesTheReasonAfterTheQueryReference() {
        for (String reason : SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED_REASONS) {
            Bm25TailOutcome outcome = Bm25TailOutcome.notApplied(reason);

            assertThat(outcome.applied()).isFalse();
            assertThat(outcome.appendedCount()).isZero();
            assertThat(outcome.diagnosticCode()).isEqualTo("bm25_tail.not_applied");
            assertThat(outcome.hintPayload(queryRef())).containsExactly(
                    Map.entry("queryTerms", List.of("submit", "refund")), Map.entry("reason", reason));
            assertThat(outcome.message()).isEqualTo("bm25Tail added no row: " + reason + ".");
        }
    }

    @Test
    void aNullQueryReferenceYieldsOnlyTheOutcomeField() {
        assertThat(Bm25TailOutcome.applied(1).hintPayload(null)).containsExactly(Map.entry("appendedCount", 1));
    }

    @Test
    void theCursorCarriesTheControlOnlyWhenApplied() {
        RetrievalControls on = RetrievalControls.defaults().withBm25Tail(true);

        assertThat(Bm25TailOutcome.applied(2).cursorControls(on).bm25Tail()).isTrue();
        assertThat(Bm25TailOutcome.applied(2).cursorControls(RetrievalControls.defaults()).bm25Tail()).isTrue();
        assertThat(Bm25TailOutcome.notApplied("no_new_row").cursorControls(on))
                .isEqualTo(RetrievalControls.defaults());
    }

    @Test
    void inconsistentOutcomesAreRefused() {
        assertThatThrownBy(() -> Bm25TailOutcome.applied(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Bm25TailOutcome("no_new_row", 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Bm25TailOutcome.notApplied("whatever")).isInstanceOf(IllegalArgumentException.class);
    }
}
