package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The rule's behaviour, exercised against synthetic sources rather than the real tracked files.
 *
 * <p>Every marker family and every counting edge lives here; exactly one test in this module —
 * {@link HotClassSizeRatchetTest} — reads production sources.
 */
class HotClassSizeFixtureTest {

    private static final String PINNED = "src/PinnedHotClass.java";

    /** Two public methods, one private, one constructor: measures 2 public methods. */
    private static final String PINNED_SOURCE =
            """
            package fx;

            public class PinnedHotClass {
                public PinnedHotClass() {}
                public void alpha() {}
                public int beta() { return 1; }
                private void hidden() {}
            }
            """;

    private static List<SizePin> roster(int lines, int methods) {
        return List.of(
                new SizePin(PINNED, SizeMetric.LINES, lines, "fixture"),
                new SizePin(PINNED, SizeMetric.PUBLIC_METHODS, methods, "fixture"));
    }

    private static String inventory(List<SizePin> pins) {
        StringBuilder text = new StringBuilder("# path\tmetric\tpin\tnote\n");
        for (SizePin pin : pins) {
            text.append(pin.path()).append('\t').append(pin.metric()).append('\t')
                    .append(pin.pin()).append('\t').append(pin.note()).append('\n');
        }
        return text.toString();
    }

    private static Path writeSource(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private static int lineCount(String content) {
        return (int) content.chars().filter(c -> c == '\n').count();
    }

    @Test
    @DisplayName("pins equal to measured: passes and publishes counts, not a boolean (FR-008)")
    void equalPinsPublishCounts(@TempDir Path root) throws IOException {
        writeSource(root, PINNED, PINNED_SOURCE);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.clean()).as("equal pins are the only green state").isTrue();
        assertThat(report.okLine(roster))
                .isEqualTo(Markers.OK + " files=1 pins=2 lines=" + lineCount(PINNED_SOURCE)
                        // Feature 330: the bucket is rendered even when this roster pins no
                        // CONSTRUCTORS row, so the line's SHAPE is constant. A bucket that appeared
                        // only when populated could vanish silently if the arity pin were dropped.
                        + " publicMethods=2 constructors=");
    }

    @Test
    @DisplayName("the OK line cannot be rendered over a dirty run (D5a)")
    void okLineRefusesWhenDirty(@TempDir Path root) throws IOException {
        writeSource(root, PINNED, PINNED_SOURCE);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE) - 1, 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.clean()).isFalse();
        assertThatThrownBy(() -> report.okLine(roster))
                .as("323 shipped a version that printed CLASS_COVERAGE_OK groups=0 beside a "
                        + "failure; the green path must be unreachable from a dirty state")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(Markers.OK);
    }

    @Test
    @DisplayName("one added line: GROWTH naming file, metric, measured and pin (US1.2)")
    void addedLineIsGrowth(@TempDir Path root) throws IOException {
        String grown = PINNED_SOURCE + "// one more line\n";
        writeSource(root, PINNED, grown);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.markers()).containsExactly(Markers.GROWTH);
        assertThat(report.violations()).hasSize(1);
        assertThat(report.violations().get(0).detail())
                .contains(PINNED)
                .contains("LINES")
                .contains("measured " + lineCount(grown))
                .contains("pin " + lineCount(PINNED_SOURCE));
    }

    @Test
    @DisplayName("LOC-neutral public method: PUBLIC_METHODS alone fails, LINES stays green (FR-011d)")
    void locNeutralPublicMethodFailsOnlyTheMethodLeg(@TempDir Path root) throws IOException {
        // A public method appears and a private one disappears: the file's line count is unchanged,
        // so only the API-surface leg can see this. It is the only case that proves the
        // public-method pin is live rather than riding on LOC.
        String neutral =
                """
                package fx;

                public class PinnedHotClass {
                    public PinnedHotClass() {}
                    public void alpha() {}
                    public int beta() { return 1; }
                    public void wasPrivate() {}
                }
                """;
        assertThat(lineCount(neutral))
                .as("the fixture is only meaningful if the line count really is unchanged")
                .isEqualTo(lineCount(PINNED_SOURCE));
        writeSource(root, PINNED, neutral);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.markers()).containsExactly(Markers.GROWTH);
        assertThat(report.violations()).hasSize(1);
        assertThat(report.violations().get(0).detail())
                .contains("PUBLIC_METHODS")
                .contains("measured 3")
                .contains("pin 2")
                .doesNotContain("LINES");
    }

    @Test
    @DisplayName("in-place edit changing no line terminator: PASSES (spec Edge Case (c))")
    void inPlaceEditPasses(@TempDir Path root) throws IOException {
        String reworded = PINNED_SOURCE.replace("private void hidden() {}", "private void other() {}");
        assertThat(lineCount(reworded)).isEqualTo(lineCount(PINNED_SOURCE));
        writeSource(root, PINNED, reworded);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.clean())
                .as("the LOC leg measures size, not whether the file was touched")
                .isTrue();
    }

    @Test
    @DisplayName("one removed line: STALE_PIN, and specifically NOT growth (US2.1)")
    void removedLineIsStalePin(@TempDir Path root) throws IOException {
        String shrunk = PINNED_SOURCE.replace("    private void hidden() {}\n", "");
        writeSource(root, PINNED, shrunk);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.markers()).containsExactly(Markers.STALE_PIN);
        assertThat(report.violations().get(0).detail())
                .contains("LINES")
                .contains("measured " + lineCount(shrunk))
                .contains("pin " + lineCount(PINNED_SOURCE));
    }

    @Test
    @DisplayName("shrink with the pin lowered to match: passes (US2.2)")
    void loweredPinAfterShrinkPasses(@TempDir Path root) throws IOException {
        String shrunk = PINNED_SOURCE.replace("    private void hidden() {}\n", "");
        writeSource(root, PINNED, shrunk);
        List<SizePin> roster = roster(lineCount(shrunk), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.clean()).isTrue();
    }

    @Test
    @DisplayName("two pairs violating at once: BOTH are reported, not just the first (D5)")
    void everyViolationIsReported(@TempDir Path root) throws IOException {
        String grownWithExtraPublic = PINNED_SOURCE.replace(
                "    private void hidden() {}\n", "    public void gamma() {}\n    // extra\n");
        writeSource(root, PINNED, grownWithExtraPublic);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.violations())
                .as("reporting only the first costs a second full reactor build to find the rest")
                .hasSize(2);
        assertThat(report.violations()).extracting(HotClassSizeRule.Violation::detail)
                .anySatisfy(detail -> assertThat(detail).contains("LINES"))
                .anySatisfy(detail -> assertThat(detail).contains("PUBLIC_METHODS"));
    }

    @Test
    @DisplayName("mixed families in one run: growth and stale-pin markers both appear (D5)")
    void mixedFamiliesBothAppear(@TempDir Path root) throws IOException {
        // Lines grow by one; public methods fall one short of a deliberately high pin.
        writeSource(root, PINNED, PINNED_SOURCE + "// grown\n");
        List<SizePin> roster = List.of(
                new SizePin(PINNED, SizeMetric.LINES, lineCount(PINNED_SOURCE), "fixture"),
                new SizePin(PINNED, SizeMetric.PUBLIC_METHODS, 3, "fixture"));

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.markers()).containsExactlyInAnyOrder(Markers.GROWTH, Markers.STALE_PIN);
    }

    @Test
    @DisplayName("a private method added: GROWTH on LINES only, public methods untouched (US1.3)")
    void privateMethodGrowsOnlyTheLocLeg(@TempDir Path root) throws IOException {
        // The scenario US1.3 actually names: growth the public-method leg cannot see. A comment
        // line would also move LINES, but only a private method proves the two legs are reading
        // different things about the same edit.
        String grown = PINNED_SOURCE.replace(
                "    private void hidden() {}\n",
                "    private void hidden() {}\n    private void alsoHidden() {}\n");
        writeSource(root, PINNED, grown);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.markers()).containsExactly(Markers.GROWTH);
        assertThat(report.violations()).hasSize(1);
        assertThat(report.violations().get(0).detail())
                .as("the diagnostic must name LINES, because that is the leg that saw it")
                .contains("LINES")
                .contains("measured " + lineCount(grown))
                .doesNotContain("PUBLIC_METHODS");
    }

    @Test
    @DisplayName("malformed inventory through evaluate(): its own marker, not CANNOT_MEASURE (FR-007)")
    void malformedInventoryHasItsOwnMarkerEndToEnd(@TempDir Path root) throws IOException {
        // The families are asserted at the parse layer too, but only this proves the Rule wrapper
        // maps them to the right marker — and that it stops BEFORE measuring, so a malformed
        // inventory cannot masquerade as a measurement problem.
        writeSource(root, PINNED, PINNED_SOURCE);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);
        String malformed = "# path\tmetric\tpin\tnote\n" + PINNED + "\tFIELDS\t10\tbad metric\n";

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, malformed);

        assertThat(report.markers())
                .as("distinct from CANNOT_MEASURE: the files are present and readable, the "
                        + "inventory describing them is not usable")
                .containsExactly(Markers.MALFORMED_INVENTORY);
        assertThat(report.violations())
                .anySatisfy(v -> assertThat(v.detail()).contains("unknown metric token 'FIELDS'"));
    }

    @Test
    @DisplayName("an absent inventory reaches evaluate() as MALFORMED_INVENTORY, not a pass")
    void absentInventoryThroughEvaluate(@TempDir Path root) throws IOException {
        writeSource(root, PINNED, PINNED_SOURCE);
        List<SizePin> roster = roster(lineCount(PINNED_SOURCE), 2);

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, null);

        assertThat(report.markers()).containsExactly(Markers.MALFORMED_INVENTORY);
        assertThat(report.clean())
                .as("no inventory means no freeze; it must never be an empty-and-therefore-green run")
                .isFalse();
    }

    @Test
    @DisplayName("missing tracked file: CANNOT_MEASURE, never a zero that satisfies the pin (US3.1)")
    void missingFileCannotMeasure(@TempDir Path root) {
        List<SizePin> roster = roster(8, 2);

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.markers()).containsExactly(Markers.CANNOT_MEASURE);
        assertThat(report.violations()).hasSize(2);
        assertThat(report.violations().get(0).detail())
                .contains(PINNED)
                .contains("does not exist");
    }

    @Test
    @DisplayName("unparseable source: CANNOT_MEASURE, not a public-method count of zero (T052a)")
    void unparseableSourceCannotMeasure(@TempDir Path root) throws IOException {
        String broken = "package fx;\npublic class PinnedHotClass { this is not java }\n";
        writeSource(root, PINNED, broken);
        List<SizePin> roster = List.of(
                new SizePin(PINNED, SizeMetric.PUBLIC_METHODS, 0, "fixture"));

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.markers())
                .as("a zero here would satisfy the pin from below and green a file nobody read")
                .containsExactly(Markers.CANNOT_MEASURE);
        assertThat(report.violations().get(0).detail()).contains("PUBLIC_METHODS");
    }

    @Test
    @DisplayName("a record-bearing source parses, and only because the level is pinned (T052b)")
    void recordBearingSourceParsesAtThePinnedLevel(@TempDir Path root) throws IOException {
        // With JavaParser's DEFAULT configuration this throws
        // "Record Declarations are not supported" — which is exactly what RetrievalService.java
        // does, since it declares 10 public nested records.
        String withRecord =
                """
                package fx;

                public class PinnedHotClass {
                    public void alpha() {}
                    public record Nested(String a) {
                        public String shouted() { return a.toUpperCase(); }
                    }
                }
                """;
        writeSource(root, PINNED, withRecord);
        List<SizePin> roster = List.of(
                new SizePin(PINNED, SizeMetric.PUBLIC_METHODS, 1, "fixture"));

        HotClassSizeRule.Report report =
                HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.clean())
                .as("a record must parse cleanly at the pinned level; if this fails, the level was "
                        + "dropped and the guard is now correctly refusing to measure rather than "
                        + "under-counting a half-parsed file — %s",
                        report.failureReport())
                .isTrue();
        assertThat(SourceSizeMeasurement.LANGUAGE_LEVEL)
                .as("pinned exactly, and to the level the project compiles at (release 25); the default "
                        + "level cannot parse the tracked files at all")
                .isEqualTo(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_25);
    }

    @Test
    @DisplayName("counting edges: constructors, nested records, nested types, interfaces, enums (SC-005)")
    void countingEdgesContributeZero(@TempDir Path root) throws IOException {
        // Every over-count that produced the ROADMAP row's false "80 public methods", in one file.
        String edges =
                """
                package fx;

                public class PinnedHotClass {
                    public static final String CONST = "x";
                    public PinnedHotClass() {}
                    public PinnedHotClass(int a) {}
                    public void alpha() {}
                    public int beta() { return 1; }
                    protected void gamma() {}
                    private void delta() {}
                    void packagePrivate() {}
                    public record Nested(String a, int b) {
                        public String shouted() { return a.toUpperCase(); }
                    }
                    public static class Inner {
                        public void innerPublic() {}
                        public void innerPublicTwo() {}
                    }
                    public interface Contract {
                        void contractMethod();
                    }
                    public enum Kind {
                        A, B;
                        public boolean isA() { return this == A; }
                    }
                }
                """;
        writeSource(root, PINNED, edges);

        SourceSizeMeasurement.Measurement measurement = SourceSizeMeasurement.measure(
                root.resolve(PINNED), SizeMetric.PUBLIC_METHODS);

        assertThat(measurement.measured())
                .as("the edge fixture contains a nested record, so this fails the moment the "
                        + "pinned language level is lost: %s", measurement.failureReason())
                .isTrue();
        assertThat(measurement.value())
                .as("exactly alpha and beta: 2 constructors, a nested record and its method, a "
                        + "nested class with 2 public methods, an interface method and an enum "
                        + "method all contribute zero")
                .isEqualTo(2);
    }

    @Test
    @DisplayName("a file with no trailing terminator reads what wc -l reads (FR-002)")
    void noTrailingNewlineMatchesWcSemantics(@TempDir Path root) throws IOException {
        writeSource(root, PINNED, "package fx;\npublic class PinnedHotClass { public void a() {} }");

        SourceSizeMeasurement.Measurement measurement =
                SourceSizeMeasurement.measure(root.resolve(PINNED), SizeMetric.LINES);

        assertThat(measurement.value())
                .as("the definition is line terminators, documented so the discrepancy with the "
                        + "visible line count is known rather than discovered")
                .isEqualTo(1);
    }
    // ---------------------------------------------------------------- feature 330: CONSTRUCTORS

    private static final String CTOR_PINNED = "src/PinnedCtorClass.java";

    /**
     * One constructor, two public methods. The trailing comment is padding: the AC3 variant
     * replaces that single line with an extra constructor, so line count is unchanged.
     */
    private static final String CTOR_PINNED_SOURCE =
            """
            package fx;

            public class PinnedCtorClass {
                public PinnedCtorClass() {}
                public void alpha() {}
                public int beta() { return 1; }
                // padding: the AC3 variant replaces this line with an extra constructor
            }
            """;

    /** Identical line count and identical public-method count; ONE more constructor. */
    private static final String CTOR_EXTRA_SOURCE =
            """
            package fx;

            public class PinnedCtorClass {
                public PinnedCtorClass() {}
                public PinnedCtorClass(int unused) {}
                public void alpha() {}
                public int beta() { return 1; }
            }
            """;

    private static List<SizePin> ctorRoster(int lines, int methods, int ctors) {
        return List.of(
                new SizePin(CTOR_PINNED, SizeMetric.LINES, lines, "fixture"),
                new SizePin(CTOR_PINNED, SizeMetric.PUBLIC_METHODS, methods, "fixture"),
                new SizePin(CTOR_PINNED, SizeMetric.CONSTRUCTORS, ctors, "fixture"));
    }

    @Test
    @DisplayName("LOC-neutral extra constructor: the ARITY leg alone fails (feature 330 US1 AC3)")
    void locNeutralConstructorFailsOnlyTheArityLeg(@TempDir Path root) throws IOException {
        // The only case that proves the arity pin is live rather than riding on LOC. Feature 324's
        // two pins cannot see this: PUBLIC_METHODS excludes constructors by type, and LINES sees no
        // growth because the extra constructor replaced a comment line.
        assertThat(lineCount(CTOR_EXTRA_SOURCE))
                .as("precondition: the two sources MUST have equal line counts, or this test is "
                        + "just another LINES-growth case wearing a different name")
                .isEqualTo(lineCount(CTOR_PINNED_SOURCE));

        writeSource(root, CTOR_PINNED, CTOR_EXTRA_SOURCE);
        List<SizePin> roster = ctorRoster(lineCount(CTOR_PINNED_SOURCE), 2, 1);

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, inventory(roster));

        // EXACTLY one violation is the whole point: the roster pins all three metrics, so if the
        // LINES or PUBLIC_METHODS legs had also moved there would be two or three violations here.
        // One violation naming CONSTRUCTORS is precisely "the arity leg alone failed".
        assertThat(report.violations())
                .as("the arity leg ALONE fails; LINES and PUBLIC_METHODS are pinned in this same "
                        + "roster and stay green, which is what makes the new metric load-bearing")
                .hasSize(1);
        assertThat(report.violations().get(0).marker()).isEqualTo(Markers.GROWTH);
        assertThat(report.violations().get(0).detail())
                .as("US1 AC2: the diagnostic names file, metric, measured and pin")
                .contains(CTOR_PINNED)
                .contains("CONSTRUCTORS")
                .contains("measured 2")
                .contains("exceeds pin 1");
    }

    @Test
    @DisplayName("a nested type's constructors contribute 0; package-private on the primary counts (SC-004)")
    void nestedConstructorsAreNotCountedAndPackagePrivateIs(@TempDir Path root) throws IOException {
        String source =
                """
                package fx;

                public class PinnedCtorClass {
                    public PinnedCtorClass() {}
                    PinnedCtorClass(int packagePrivate) {}
                    private PinnedCtorClass(String s) {}
                    public record Nested(int a) {
                        public Nested {}
                        public Nested(String s) { this(1); }
                    }
                }
                """;
        writeSource(root, CTOR_PINNED, source);
        // Three on the primary type at three visibilities; the nested record's two contribute none.
        List<SizePin> roster = List.of(
                new SizePin(CTOR_PINNED, SizeMetric.CONSTRUCTORS, 3, "fixture"));

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.clean())
                .as("3 = public + package-private + private on the primary type. Counting the "
                        + "nested record's two would give 5; a public-only count would give 1, and "
                        + "would be blind to the same-package overload this metric exists to catch")
                .isTrue();
    }

    @Test
    @DisplayName("a green arity roster publishes the concrete count, not an empty bucket")
    void greenArityRosterPublishesItsCount(@TempDir Path root) throws IOException {
        writeSource(root, CTOR_PINNED, CTOR_PINNED_SOURCE);
        List<SizePin> roster = ctorRoster(lineCount(CTOR_PINNED_SOURCE), 2, 1);

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.clean()).isTrue();
        assertThat(report.okLine(roster))
                .as("the arity count is published as a number, in its own bucket — the other "
                        + "fixtures only ever show the empty-bucket shape")
                .isEqualTo(Markers.OK + " files=1 pins=3 lines=" + lineCount(CTOR_PINNED_SOURCE)
                        + " publicMethods=2 constructors=1");
    }

    @Test
    @DisplayName("a constructor DELETED below its arity pin is a stale pin, not growth (feature 330 US2)")
    void deletedConstructorIsAStalePin(@TempDir Path root) throws IOException {
        writeSource(root, CTOR_PINNED, CTOR_PINNED_SOURCE);
        List<SizePin> roster = List.of(new SizePin(CTOR_PINNED, SizeMetric.CONSTRUCTORS, 2, "fixture"));

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.violations()).hasSize(1);
        assertThat(report.violations().get(0).marker()).isEqualTo(Markers.STALE_PIN);
        assertThat(report.violations().get(0).detail())
                .contains("CONSTRUCTORS")
                .contains("lower the pin in the same change");
    }

    @Test
    @DisplayName("an unparseable source is CANNOT_MEASURE on the arity metric, never a count (feature 330 FR-006)")
    void unparseableSourceCannotBeMeasuredForArity(@TempDir Path root) throws IOException {
        writeSource(root, CTOR_PINNED, "package fx; public class PinnedCtorClass { this is not java");
        List<SizePin> roster = List.of(new SizePin(CTOR_PINNED, SizeMetric.CONSTRUCTORS, 1, "fixture"));

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, inventory(roster));

        assertThat(report.violations()).hasSize(1);
        assertThat(report.violations().get(0).marker())
                .as("a half-parsed source must not yield a constructor count that satisfies a pin "
                        + "from below — feature 324's headline defect, on the new metric")
                .isEqualTo(Markers.CANNOT_MEASURE);
    }

    @Test
    @DisplayName("an unknown metric token is a malformed inventory, not a skipped row (feature 330 FR-005)")
    void unknownMetricTokenIsMalformed(@TempDir Path root) throws IOException {
        writeSource(root, CTOR_PINNED, CTOR_PINNED_SOURCE);
        List<SizePin> roster = List.of(new SizePin(CTOR_PINNED, SizeMetric.CONSTRUCTORS, 1, "fixture"));
        String malformed = "# path\tmetric\tpin\tnote\n" + CTOR_PINNED + "\tCTORS\t1\tfixture\n";

        // Asserting through the RULE, not just the parser, so the marker FAMILY is pinned. A test
        // that only checked faults().isNotEmpty() would green on any fault class at all while
        // claiming FR-005 coverage (diff-gate finding).
        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, roster, malformed);

        // Two violations, and BOTH are malformed-inventory: the unknown token, and the roster
        // mismatch it necessarily causes (the pinned CONSTRUCTORS pair now has no row). Asserting
        // the family across every violation is the point — a single unrecognised token must never
        // degrade into a skip, because a skipped row is an untracked file.
        assertThat(report.violations()).extracting(HotClassSizeRule.Violation::marker)
                .as("CTORS is not CONSTRUCTORS: every resulting violation is MALFORMED_INVENTORY, "
                        + "never growth and never a silent skip")
                .containsOnly(Markers.MALFORMED_INVENTORY);
        assertThat(report.violations()).extracting(HotClassSizeRule.Violation::detail)
                .as("and the offending token is named, so the fix is obvious")
                .anySatisfy(detail -> assertThat(detail).contains("CTORS"));
    }

}
