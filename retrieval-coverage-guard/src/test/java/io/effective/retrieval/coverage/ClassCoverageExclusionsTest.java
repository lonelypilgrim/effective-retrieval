package io.effective.retrieval.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.coverage.AggregateCoverageReport.Counter;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Parsing and validation of the committed exclusion list.
 *
 * <p>Every rejection rule in the format contract gets its own test. The point is not that bad input
 * fails — it is that bad input fails <b>as a structural defect</b> and never as a coverage verdict,
 * because a guard that reports a typo as a stale exclusion has stopped being able to tell its
 * failure families apart.
 */
class ClassCoverageExclusionsTest {

    private static final String OK_ENTRY = "io/effective/test/Thing\tLINE\tfiled as a gap";

    @Test
    @DisplayName("a well-formed list parses with no defects and keys entries by (class, counter)")
    void wellFormedListParses() {
        ClassCoverageExclusions exclusions = ClassCoverageExclusions.parse(List.of(
                ClassCoverageExclusions.HEADER,
                "# a comment is ignored",
                "",
                OK_ENTRY,
                "io/effective/test/Thing\tBRANCH\tsame class, other counter"));

        assertThat(exclusions.defects()).isEmpty();
        assertThat(exclusions.size()).isEqualTo(2);
        assertThat(exclusions.find("io/effective/test/Thing", Counter.LINE))
                .hasValueSatisfying(entry -> assertThat(entry.reason()).isEqualTo("filed as a gap"));
        assertThat(exclusions.find("io/effective/test/Other", Counter.LINE)).isEmpty();
    }

    @Test
    @DisplayName("nested and inner class names are accepted — they are separate class elements")
    void nestedClassNamesAreAccepted() {
        // 6 of the 20 real LINE gaps are nested types (PluginCommands$ListPlugins and friends).
        ClassCoverageExclusions exclusions = ClassCoverageExclusions.parse(List.of(
                ClassCoverageExclusions.HEADER,
                "io/effective/test/Outer$Inner\tLINE\tnested types are separate class elements"));

        assertThat(exclusions.defects()).isEmpty();
        assertThat(exclusions.find("io/effective/test/Outer$Inner", Counter.LINE)).isPresent();
    }

    @Test
    @DisplayName("an absent file is a defect, not an empty list")
    void absentFileIsADefect() {
        // Silently reading a missing file as "no exclusions" would turn a deleted list into a
        // stricter gate that then fails for the wrong reason — and a misplaced one into silence.
        ClassCoverageExclusions exclusions =
                ClassCoverageExclusions.load(Path.of("does", "not", "exist.tsv"));

        assertThat(exclusions.defects())
                .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .contains("absent or unreadable");
    }

    @Test
    @DisplayName("a missing or wrong header is a defect")
    void headerIsRequired() {
        assertThat(ClassCoverageExclusions.parse(List.of(OK_ENTRY)).defects())
                .anySatisfy(defect -> assertThat(defect).contains("line 1").contains("header"));
        assertThat(ClassCoverageExclusions.parse(List.of()).defects())
                .anySatisfy(defect -> assertThat(defect).contains("an empty file"));
        assertThat(ClassCoverageExclusions.parse(
                        List.of("#format\tclass-coverage-exclusions/2", OK_ENTRY))
                        .defects())
                .as("a bumped version is not silently accepted — the shape may have changed")
                .isNotEmpty();
    }

    @Test
    @DisplayName("a wrong field count is a defect naming the line")
    void fieldCountIsChecked() {
        assertThat(ClassCoverageExclusions.parse(
                        List.of(ClassCoverageExclusions.HEADER, "io/effective/test/Thing\tLINE"))
                        .defects())
                .anySatisfy(defect ->
                        assertThat(defect).contains("line 2").contains("found 2"));
    }

    @Test
    @DisplayName("a counter other than LINE or BRANCH is a defect")
    void counterMustBeKnown() {
        assertThat(ClassCoverageExclusions.parse(
                        List.of(ClassCoverageExclusions.HEADER, "io/effective/test/Thing\tINSTRUCTION\twhy"))
                        .defects())
                .anySatisfy(defect ->
                        assertThat(defect).contains("LINE or BRANCH").contains("INSTRUCTION"));
    }

    @Test
    @DisplayName("an empty or whitespace-only reason is a defect")
    void reasonIsRequired() {
        assertThat(ClassCoverageExclusions.parse(
                        List.of(ClassCoverageExclusions.HEADER, "io/effective/test/Thing\tLINE\t"))
                        .defects())
                .anySatisfy(defect -> assertThat(defect).contains("needs a reason"));
        assertThat(ClassCoverageExclusions.parse(
                        List.of(ClassCoverageExclusions.HEADER, "io/effective/test/Thing\tLINE\t   "))
                        .defects())
                .anySatisfy(defect -> assertThat(defect).contains("needs a reason"));
    }

    @Test
    @DisplayName("a dotted binary name is a defect — the report emits slash-separated VM names")
    void dottedNamesAreRejected() {
        assertThat(ClassCoverageExclusions.parse(
                        List.of(ClassCoverageExclusions.HEADER, "io.effective.test.Thing\tLINE\twhy"))
                        .defects())
                .anySatisfy(defect ->
                        assertThat(defect).contains("not a VM class name").contains("dotted"));
    }

    @Test
    @DisplayName("a wildcard is a defect — the list is a CLOSED set of exact names (FR-006)")
    void wildcardsAreRejected() {
        // This is the rule that keeps the list honest. A pattern admits classes that did not exist
        // when anyone reviewed it, which is exactly the invisibility this guard exists to remove.
        for (String pattern : List.of("io/effective/test/*\tLINE\twhy", "io/effective/**\tLINE\twhy",
                "io/effective/test/Thin?\tLINE\twhy")) {
            assertThat(ClassCoverageExclusions.parse(
                            List.of(ClassCoverageExclusions.HEADER, pattern))
                            .defects())
                    .as("pattern `%s` must be rejected", pattern)
                    .anySatisfy(defect -> assertThat(defect).contains("never a wildcard"));
        }
    }

    @Test
    @DisplayName("a duplicate (class, counter) pair is a defect; the same class twice on DIFFERENT counters is not")
    void duplicateKeysAreRejected() {
        assertThat(ClassCoverageExclusions.parse(List.of(
                        ClassCoverageExclusions.HEADER,
                        OK_ENTRY,
                        "io/effective/test/Thing\tLINE\tsaid twice"))
                        .defects())
                .anySatisfy(defect -> assertThat(defect).contains("duplicate").contains("line 3"));

        assertThat(ClassCoverageExclusions.parse(List.of(
                        ClassCoverageExclusions.HEADER,
                        OK_ENTRY,
                        "io/effective/test/Thing\tBRANCH\tdifferent counter, legal"))
                        .defects())
                .isEmpty();
    }

    @Test
    @DisplayName("every defect on a bad line is reported, and a bad line never becomes a silent entry")
    void defectsAreTotalNotFirstOnly() {
        // Skipping a line quietly can false-green (a pair meant to be checked disappears) and
        // false-fail (a pair meant to be exempt disappears). Neither is acceptable, so the parser
        // reports and drops rather than reporting and guessing.
        ClassCoverageExclusions exclusions = ClassCoverageExclusions.parse(List.of(
                ClassCoverageExclusions.HEADER, "io.effective.Bad\tNOPE\t"));

        assertThat(exclusions.defects()).hasSize(3);
        assertThat(exclusions.size()).isZero();
    }

    @Test
    @DisplayName("the committed list itself is well formed")
    void theCommittedListParses() {
        // The real file, not a fixture. A typo committed to it would otherwise only surface at
        // verify, in the module that runs last.
        ClassCoverageExclusions committed = ClassCoverageExclusions.load(
                Path.of("src", "test", "resources", "class-coverage-exclusions.tsv"));

        assertThat(committed.defects()).isEmpty();
        assertThat(committed.entries())
                .allSatisfy(entry -> assertThat(entry.reason().trim()).isNotEmpty());
    }
}
