package io.effective.retrieval.core.runtime.negative;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 — the {@link ConstraintEvidence#ORDER} total order {@code (type, id, file, line)} with null
 * file/line sorting LAST (R4/FR-012). Exhaustive small-matrix coverage of every tie-break axis.
 */
class ConstraintEvidenceOrderTest {

    private static ConstraintEvidence ev(String type, String id, String file, Integer line) {
        return new ConstraintEvidence(type, id, file, line, null);
    }

    private static List<String> sortedIds(List<ConstraintEvidence> rows) {
        List<ConstraintEvidence> copy = new ArrayList<>(rows);
        copy.sort(ConstraintEvidence.ORDER);
        return copy.stream().map(ConstraintEvidence::id).toList();
    }

    @Test
    void typeIsThePrimaryKey() {
        assertThat(sortedIds(List.of(
                ev("z.kind", "a", "f", 1),
                ev("a.kind", "b", "f", 1))))
                .containsExactly("b", "a");
    }

    @Test
    void idBreaksTypeTies() {
        assertThat(sortedIds(List.of(
                ev("k", "id-c", "f", 1),
                ev("k", "id-a", "f", 1),
                ev("k", "id-b", "f", 1))))
                .containsExactly("id-a", "id-b", "id-c");
    }

    @Test
    void fileBreaksIdTiesWithNullFileLast() {
        List<ConstraintEvidence> rows = List.of(
                ev("k", "id", null, 1),
                ev("k", "id", "a.xml", 1),
                ev("k", "id", "b.xml", 1));
        List<ConstraintEvidence> copy = new ArrayList<>(rows);
        copy.sort(ConstraintEvidence.ORDER);
        // populated files ascend; null file sorts LAST.
        assertThat(copy.stream().map(ConstraintEvidence::file).toList())
                .containsExactly("a.xml", "b.xml", null);
    }

    @Test
    void lineBreaksFileTiesWithNullLineLast() {
        List<ConstraintEvidence> rows = List.of(
                ev("k", "id", "f.xml", null),
                ev("k", "id", "f.xml", 5),
                ev("k", "id", "f.xml", 2));
        List<ConstraintEvidence> copy = new ArrayList<>(rows);
        copy.sort(ConstraintEvidence.ORDER);
        assertThat(copy.stream().map(ConstraintEvidence::line).toList())
                .containsExactly(2, 5, null); // null line sorts last.
    }

    @Test
    void nullFileSortsAfterAnyPopulatedFile() {
        List<ConstraintEvidence> rows = List.of(
                ev("k", "id", null, 9),
                ev("k", "id", "z.xml", 1));
        List<ConstraintEvidence> copy = new ArrayList<>(rows);
        copy.sort(ConstraintEvidence.ORDER);
        assertThat(copy.get(0).file()).isEqualTo("z.xml");
        assertThat(copy.get(1).file()).isNull();
    }
}
