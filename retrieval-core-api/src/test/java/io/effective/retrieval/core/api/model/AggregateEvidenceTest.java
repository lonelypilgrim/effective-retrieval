package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 499 (T003): the shared evidence rule. {@code sortAndCap} must stay the ordinary merge's rule
 * exactly (no collapse); {@code assemble} collapses equal entries before the cap and is independent of
 * input order.
 */
class AggregateEvidenceTest {

    private static Evidence ev(String path, Integer start, Integer end, String reason, String snippet,
            String producer, Confidence confidence, EvidencePrecision precision) {
        return new Evidence(producer, path, start, end, snippet, reason, confidence, precision);
    }

    private static Evidence at(String path, int line) {
        return ev(path, line, line, "r", "", "p", Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
    }

    @Test
    void canonicalOrderComparesTheSevenKeysInOrderNullsFirst() {
        // Each consecutive pair differs ONLY in the key the comment names, and the expected order is the
        // one that key alone dictates — so a reordered or dropped key misplaces exactly one pair.
        List<Evidence> expected = List.of(
                ev(null, 1, 1, "r", "", "p", Confidence.EXACT, null),           // sourcePath null first
                ev("a", null, null, "r", "", "p", Confidence.EXACT, null),      // lineStart null first
                ev("a", 1, null, "r", "", "p", Confidence.EXACT, null),         // lineEnd null first
                ev("a", 1, 1, "r", "", "p", Confidence.EXACT, null),
                ev("a", 1, 2, "r", "", "p", Confidence.EXACT, null),            // lineEnd
                ev("a", 2, 2, "a-reason", "", "p", Confidence.EXACT, null),     // lineStart beats reason
                ev("a", 2, 2, "b-reason", null, "p", Confidence.EXACT, null),   // reason, then snippet null
                ev("a", 2, 2, "b-reason", "s", "p", Confidence.EXACT, null),    // snippet
                ev("a", 2, 2, "b-reason", "s", "q", Confidence.EXACT, null),    // producer
                ev("a", 2, 2, "b-reason", "s", "q", Confidence.INFERRED, null), // confidence by name
                ev("b", 1, 1, "r", "", "p", Confidence.EXACT, null));           // sourcePath
        List<Evidence> shuffled = new ArrayList<>(expected);
        Collections.reverse(shuffled);
        shuffled.sort(AggregateEvidence.CANONICAL_ORDER);
        assertThat(shuffled).containsExactlyElementsOf(expected);
    }

    @Test
    void canonicalOrderIgnoresPrecisionSoOrdinaryMergesKeepTheirOrder() {
        Evidence file = ev("a", 1, 1, "r", "", "p", Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        Evidence line = ev("a", 1, 1, "r", "", "p", Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
        assertThat(AggregateEvidence.CANONICAL_ORDER.compare(file, line)).isZero();
        // ...so the ordinary merge keeps arrival order between them (stable sort).
        assertThat(AggregateEvidence.sortAndCap(List.of(line, file))).containsExactly(line, file);
        assertThat(AggregateEvidence.sortAndCap(List.of(file, line))).containsExactly(file, line);
    }

    @Test
    void sortAndCapNeverCollapsesAndCapsAfterSorting() {
        List<Evidence> input = new ArrayList<>();
        for (int line = 12; line >= 1; line--) {
            input.add(at("f", line));
        }
        input.add(at("f", 1)); // an equal duplicate of the lowest entry
        List<Evidence> result = AggregateEvidence.sortAndCap(input);
        assertThat(result).hasSize(AggregateEvidence.CAP);
        assertThat(result).extracting(Evidence::lineStart).containsExactly(1, 1, 2, 3, 4, 5, 6, 7);
    }

    @Test
    void assembleCollapsesEqualEntriesBeforeTheCapSoADuplicateFreesASlot() {
        List<Evidence> input = new ArrayList<>();
        for (int line = 1; line <= 9; line++) {
            input.add(at("f", line));
        }
        input.add(at("f", 1));
        input.add(at("f", 2));
        List<Evidence> result = AggregateEvidence.assemble(input);
        assertThat(result).hasSize(AggregateEvidence.CAP);
        assertThat(result).extracting(Evidence::lineStart).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
        assertThat(result).doesNotHaveDuplicates();
    }

    @Test
    void assembleIsIndependentOfInputOrderEvenAcrossPrecision() {
        Evidence file = ev("a", 1, 1, "r", "", "p", Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        Evidence line = ev("a", 1, 1, "r", "", "p", Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
        Evidence none = ev("a", 1, 1, "r", "", "p", Confidence.EXACT, null);
        Evidence other = at("b", 3);
        List<Evidence> one = AggregateEvidence.assemble(List.of(other, line, none, file, line));
        List<Evidence> two = AggregateEvidence.assemble(List.of(file, none, other, line));
        assertThat(one).isEqualTo(two);
        // precision is the LAST key, nulls first, then by name: FILE_LEVEL < PARTIAL_LINE.
        assertThat(one).containsExactly(none, file, line, other);
    }

    @Test
    void emptyAndNullInputsYieldAnEmptyList() {
        assertThat(AggregateEvidence.sortAndCap(null)).isEmpty();
        assertThat(AggregateEvidence.sortAndCap(List.of())).isEmpty();
        assertThat(AggregateEvidence.assemble(null)).isEmpty();
        assertThat(AggregateEvidence.assemble(List.of())).isEmpty();
    }
}
