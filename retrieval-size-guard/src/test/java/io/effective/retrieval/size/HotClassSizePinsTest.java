package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The malformed-inventory families, one exact case each.
 *
 * <p>They are enumerated separately rather than folded into a single "rejects bad input" test
 * because the whole value of a marker vocabulary is that the families cannot collapse into one
 * another.
 */
class HotClassSizePinsTest {

    private static final String PATH = "src/PinnedHotClass.java";

    private static final List<SizePin> ROSTER = List.of(
            new SizePin(PATH, SizeMetric.LINES, 10, "fixture"),
            new SizePin(PATH, SizeMetric.PUBLIC_METHODS, 2, "fixture"));

    private static final String WELL_FORMED =
            "# path\tmetric\tpin\tnote\n"
                    + PATH + "\tLINES\t10\tfixture\n"
                    + PATH + "\tPUBLIC_METHODS\t2\tfixture\n";

    @Test
    @DisplayName("a well-formed inventory parses to exactly the roster")
    void wellFormedParses() {
        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(WELL_FORMED, ROSTER);

        assertThat(parsed.valid()).isTrue();
        assertThat(parsed.pins()).hasSize(2);
        assertThat(parsed.pins().get(0).pin()).isEqualTo(10);
        assertThat(parsed.pins().get(1).metric()).isEqualTo(SizeMetric.PUBLIC_METHODS);
    }

    @Test
    @DisplayName("comments and blank lines are ignored, not counted as rows")
    void commentsAndBlanksIgnored() {
        String text = "# leading comment\n\n" + WELL_FORMED + "\n#trailing\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isTrue();
        assertThat(parsed.pins()).hasSize(2);
    }

    @Test
    @DisplayName("absent inventory is malformed")
    void absentInventory() {
        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(null, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults()).containsExactly("inventory is absent");
    }

    @Test
    @DisplayName("empty inventory is malformed — an empty freeze is not a freeze")
    void emptyInventory() {
        HotClassSizePins.Parsed parsed = HotClassSizePins.parse("# only a comment\n", ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults()).contains("inventory contains no data rows");
    }

    @Test
    @DisplayName("wrong column count names the line and the count found")
    void wrongColumnCount() {
        String text = PATH + "\tLINES\t10\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults().get(0))
                .isEqualTo("line 1: expected 4 tab-separated columns, found 3");
    }

    @Test
    @DisplayName("an unknown metric token is a fault, NOT a silently skipped row")
    void unknownMetricToken() {
        String text = PATH + "\tFIELDS\t10\tfixture\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults())
                .as("a skipped row is an un-tracked file; there is no catch-all arm")
                .anySatisfy(fault -> assertThat(fault)
                        .isEqualTo("line 1: unknown metric token 'FIELDS'"));
    }

    @Test
    @DisplayName("a non-integer pin names the offending token")
    void nonIntegerPin() {
        String text = PATH + "\tLINES\tfour thousand\tfixture\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults().get(0))
                .isEqualTo("line 1: pin 'four thousand' is not an integer");
    }

    @Test
    @DisplayName("a negative pin is rejected")
    void negativePin() {
        String text = PATH + "\tLINES\t-1\tfixture\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults().get(0)).isEqualTo("line 1: pin '-1' is negative");
    }

    @Test
    @DisplayName("a duplicate (path, metric) pair is rejected, not last-wins")
    void duplicatePair() {
        String text = WELL_FORMED + PATH + "\tLINES\t99\tsecond\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults())
                .anySatisfy(fault -> assertThat(fault).contains("duplicate (path, metric)"));
    }

    @Test
    @DisplayName("a wildcard in a path is rejected — an exact roster admits no globs")
    void wildcardPath() {
        String text = "src/*.java\tLINES\t10\tfixture\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults())
                .anySatisfy(fault -> assertThat(fault)
                        .isEqualTo("line 1: wildcard in path 'src/*.java'"));
    }

    @Test
    @DisplayName("a MISSING roster row is a fault — deleting a row cannot un-track a file")
    void missingRosterRow() {
        String text = "# path\tmetric\tpin\tnote\n" + PATH + "\tLINES\t10\tfixture\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid())
                .as("this is the quiet-degradation shape: a deleted row leaves a green build over "
                        + "a file nobody is measuring")
                .isFalse();
        assertThat(parsed.faults())
                .containsExactly("roster mismatch: no row for " + PATH + " PUBLIC_METHODS");
    }

    @Test
    @DisplayName("an EXTRA row outside the roster is a fault")
    void extraRosterRow() {
        String text = WELL_FORMED + "src/Other.java\tLINES\t5\textra\n";

        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(text, ROSTER);

        assertThat(parsed.valid()).isFalse();
        assertThat(parsed.faults())
                .containsExactly("roster mismatch: unexpected row for src/Other.java LINES");
    }
}
