package io.effective.retrieval.coverage;

import static io.effective.retrieval.coverage.CoverageXmlFixtures.Cls;
import static io.effective.retrieval.coverage.CoverageXmlFixtures.Group;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.coverage.ClassCoverageFloorRule.Floors;
import io.effective.retrieval.coverage.ClassCoverageFloorRule.ReactorModule;
import io.effective.retrieval.coverage.ClassCoverageFloorRule.Result;
import io.effective.retrieval.coverage.ClassCoverageFloorRule.ShapePin;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The behaviour of the reactor-wide class coverage floor, exercised against synthetic reports.
 *
 * <p>Every failure family gets its own test, because the whole value of the four markers is that
 * they stay distinguishable — a suite that only asserted "the build failed" would let
 * {@code STALE_EXCLUSION} and {@code MALFORMED_EXCLUSIONS} collapse into each other without anyone
 * noticing, which is the ambiguity the spec gate flagged at r3.
 */
class ClassCoverageFloorFixtureTest {

    private static final Floors FLOORS = new Floors(0.50, 0.50);
    private static final ShapePin TINY_PIN = new ShapePin(1, 1);

    private static final ReactorModule GATED = new ReactorModule("mod-a", true, false);

    private static Result evaluate(String xml, List<String> exclusionLines, List<ReactorModule> modules) {
        try {
            AggregateCoverageReport report = AggregateCoverageReport.parse(
                    new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            return new ClassCoverageFloorRule(FLOORS, TINY_PIN)
                    .evaluate(report, ClassCoverageExclusions.parse(exclusionLines), modules);
        } catch (Exception e) {
            throw new AssertionError("fixture failed to parse", e);
        }
    }

    private static Result evaluate(String xml, List<String> exclusionLines) {
        return evaluate(xml, exclusionLines, List.of(GATED));
    }

    @Nested
    @DisplayName("the floor itself")
    class TheFloor {

        @Test
        @DisplayName("a class below the LINE floor with no exclusion fails, naming class, ratio and floor")
        void belowLineFloorFails() {
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/Rotten", 8, 2))));

            Result result = evaluate(xml, CoverageXmlFixtures.exclusions());

            assertThat(result.clean()).isFalse();
            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.BELOW_FLOOR)
                    .contains("io/effective/test/Rotten")
                    .contains("ratio=0.2000")
                    .contains("floor=0.50")
                    .contains("2 of 10 covered");
        }

        @Test
        @DisplayName("a class AT the floor passes — the bound is >=, not >")
        void exactlyAtTheFloorPasses() {
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/Exactly", 5, 5))));

            assertThat(evaluate(xml, CoverageXmlFixtures.exclusions()).clean()).isTrue();
        }

        @Test
        @DisplayName("LINE at the floor but BRANCH below it fails ON THE BRANCH COUNTER (US1.3)")
        void branchOnlyFailureIsCaught() {
            // 10 of the 30 real below-floor classes are BRANCH-only. A LINE-only floor is blind to
            // every one of them, and "ships at 20% branch coverage" is the failure ROADMAP #139
            // actually names.
            String xml = CoverageXmlFixtures.aggregate(new Group(
                    "mod-a", List.of(Cls.of("io/effective/test/BranchRot", 1, 9, 13, 7))));

            Result result = evaluate(xml, CoverageXmlFixtures.exclusions());

            assertThat(result.clean()).isFalse();
            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.BELOW_FLOOR)
                    .contains("io/effective/test/BranchRot BRANCH")
                    .contains("ratio=0.3500");
            assertThat(result.report())
                    .as("its LINE coverage is 0.90 and must not be reported as a violation")
                    .doesNotContain("BranchRot LINE");
        }

        @Test
        @DisplayName("a counter with no code at all is out of scope, not a violation (FR-004a)")
        void zeroTotalCounterIsNotAViolation() {
            // 62 class elements in this reactor have NO LINE counter element and 533 have no
            // BRANCH element (1430 - 897). JaCoCo emits no present-but-zero counters at all, so
            // this fixture pins a defensive branch, not an observed one; the real classes are
            // protected by absence. Reading 0/0 as 0.0 would false-fail them if that changed.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(
                            Cls.line("io/effective/test/Marker", 0, 0),
                            Cls.line("io/effective/test/Real", 1, 9))));

            Result result = evaluate(xml, CoverageXmlFixtures.exclusions());

            assertThat(result.clean()).isTrue();
            assertThat(result.checkedLine())
                    .as("the zero-total class is not counted as checked either — it was skipped, "
                            + "not passed, and the published count must say so")
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("a class covered only through ANOTHER module's group passes — the refutation, as a test")
        void crossModuleCreditPasses() {
            // This is the measured defect that killed the per-module instrument: 71 of 91
            // below-floor classes are at or above the floor once the whole suite is counted.
            // The rule must never care which group supplied the coverage.
            // Own module: 0 of 10 covered. Another module's tests: 12 of 12. Reactor-wide 12 of 22
            // = 0.5455, above the floor. This is DescribeArtifactStructureRenderer's real shape
            // (0.000 in retrieval-mcp's own report, 0.676 in the aggregate) reduced to a fixture.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/RenderedElsewhere", 10, 0))),
                    new Group("mod-b", List.of(Cls.line("io/effective/test/RenderedElsewhere", 0, 12))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions(),
                    List.of(GATED, new ReactorModule("mod-b", true, false)));

            assertThat(result.report()).isEmpty();
            assertThat(result.clean())
                    .as("12 of 22 lines covered across the reactor = 0.5455, above the floor")
                    .isTrue();
        }
    }

    @Nested
    @DisplayName("exclusions: applied, stale, malformed")
    class Exclusions {

        @Test
        @DisplayName("an exclusion suppresses its own (class, counter) and nothing else")
        void exclusionIsScopedToOnePair() {
            String xml = CoverageXmlFixtures.aggregate(new Group(
                    "mod-a", List.of(Cls.of("io/effective/test/Both", 8, 2, 8, 2))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions("io/effective/test/Both\tBRANCH\tbranch gap filed"));

            assertThat(result.clean())
                    .as("LINE is still below the floor and still gated")
                    .isFalse();
            assertThat(result.report())
                    .contains("io/effective/test/Both LINE")
                    .doesNotContain("Both BRANCH");
            assertThat(result.exclusionsApplied()).isEqualTo(1);
        }

        @Test
        @DisplayName("an entry whose class now MEETS the floor is stale — the list is exact, not a ceiling")
        void exclusionThatIsNoLongerNeededIsStale() {
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/Fixed", 1, 9))));

            Result result = evaluate(
                    xml, CoverageXmlFixtures.exclusions("io/effective/test/Fixed\tLINE\twas untested"));

            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.STALE_EXCLUSION)
                    .contains("now at 0.9000")
                    .contains("Delete the entry");
        }

        @Test
        @DisplayName("a WELL-FORMED entry naming an absent class is STALE, never malformed (the FR-008a split)")
        void absentClassIsStaleNotMalformed() {
            // The spec gate pinned this at r3: one name can satisfy both readings, and if the guard
            // reports it as malformed the two markers stop meaning different things.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/Present", 1, 9))));

            Result result = evaluate(
                    xml, CoverageXmlFixtures.exclusions("io/effective/test/Deleted\tLINE\tdeleted last week"));

            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.STALE_EXCLUSION)
                    .contains("io/effective/test/Deleted")
                    .doesNotContain(ClassCoverageFloorRule.MALFORMED_EXCLUSIONS);
        }

        @Test
        @DisplayName("an entry whose counter lost all its code is STALE (FR-008b), not below-floor")
        void undefinedRatioExclusionIsStale() {
            // Without this the FR-004a ban on zero-total exclusions is unenforced at the only
            // moment it matters, and the entry becomes a permanent amnesty.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/NowAnInterface", 0, 0))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions("io/effective/test/NowAnInterface\tLINE\tonce had a body"));

            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.STALE_EXCLUSION)
                    .contains("no code at all")
                    .doesNotContain(ClassCoverageFloorRule.BELOW_FLOOR)
                    .doesNotContain(ClassCoverageFloorRule.MALFORMED_EXCLUSIONS);
        }

        @Test
        @DisplayName("a class whose counter VANISHED is stale, and the message does not guess why")
        void absentCounterDoesNotAssertDeletion() {
            // This is the shape JaCoCo actually emits: measured against the real aggregate, it
            // never writes a present-but-zero counter — a counter with no code has no <counter>
            // element at all. So "the class was reduced to an interface" arrives HERE, and an
            // earlier message that said only "deleted or renamed" made a false statement about a
            // class that still exists. The fix is not a better guess; it is not guessing.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/NowAnInterface", 1, 9))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions(
                            "io/effective/test/NowAnInterface\tBRANCH\tonce had branches"));

            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.STALE_EXCLUSION)
                    .contains("carries no BRANCH counter")
                    .contains("deleted or renamed")
                    .contains("no longer has any branch code");
        }

        @Test
        @DisplayName("a malformed list fails with the MALFORMED marker and suppresses coverage verdicts")
        void malformedListReportsItsOwnMarkerAndNothingElse() {
            // The parse-level defects are covered by ClassCoverageExclusionsTest; this asserts what
            // the RULE does with them. The second half is the point: the same report also contains a
            // class below the floor, and the guard must NOT report it — every verdict derived from
            // an exclusion list it has just declared untrustworthy is unreliable, including the
            // silences, and mixing the two families is how a marker stops meaning one thing.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/Rotten", 9, 1))));

            Result result = evaluate(
                    xml, List.of(ClassCoverageExclusions.HEADER, "io.effective.Dotted\tNOPE\t"));

            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.MALFORMED_EXCLUSIONS)
                    .contains("not a VM class name")
                    .contains("LINE or BRANCH")
                    .contains("needs a reason");
            assertThat(result.report())
                    .doesNotContain(ClassCoverageFloorRule.BELOW_FLOOR)
                    .doesNotContain(ClassCoverageFloorRule.STALE_EXCLUSION);
        }
    }

    @Nested
    @DisplayName("cannot measure: the failures that look like success")
    class CannotMeasure {

        @Test
        @DisplayName("an aggregate with no groups fails — 322 measured that this leaves the build SUCCESS")
        void zeroGroupAggregateCannotMeasure() {
            String xml = CoverageXmlFixtures.aggregateWithoutGroups(
                    List.of(Cls.line("io/effective/test/Orphan", 1, 9)));

            Result result = evaluate(xml, CoverageXmlFixtures.exclusions());

            assertThat(result.report()).contains(ClassCoverageFloorRule.CANNOT_MEASURE);
            assertThat(result.report()).contains("0 groups");
        }

        @Test
        @DisplayName("a GATED module missing from the aggregate fails, naming it (FR-010d)")
        void missingGatedModuleCannotMeasure() {
            // A minimum size pin cannot see this: a new module that never enters the aggregate
            // leaves the counts perfectly satisfied while shipping entirely ungated.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/A", 1, 9))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions(),
                    List.of(GATED, new ReactorModule("mod-newcomer", true, false)));

            assertThat(result.report())
                    .contains(ClassCoverageFloorRule.CANNOT_MEASURE)
                    .contains("mod-newcomer")
                    .contains("do NOT");
        }

        @Test
        @DisplayName("a module with main sources AND jacoco.skip is allowed to be absent — the carve-out")
        void jacocoSkipModuleMayBeAbsent() {
            // retrieval-distribution and samples/sample-enterprise-app are exactly this shape. An
            // over-read of FR-010d as "every module with main sources" false-fails a green tree.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/A", 1, 9))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions(),
                    List.of(GATED, new ReactorModule("mod-skipped", true, true)));

            assertThat(result.clean()).isTrue();
        }

        @Test
        @DisplayName("a module with NO main sources may be absent — it contributes no classes to gate")
        void sourcelessModuleMayBeAbsent() {
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/A", 1, 9))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions(),
                    List.of(GATED, new ReactorModule("mod-tests-only", false, false)));

            assertThat(result.clean()).isTrue();
        }

        @Test
        @DisplayName("an aggregate SMALLER than the pin fails; a LARGER one passes — the pin is a minimum")
        void shapePinIsAMinimum() {
            String xml = CoverageXmlFixtures.aggregate(new Group(
                    "mod-a",
                    List.of(Cls.line("io/effective/test/A", 1, 9), Cls.line("io/effective/test/B", 1, 9))));
            AggregateCoverageReport report = parse(xml);
            ClassCoverageExclusions none = ClassCoverageExclusions.parse(CoverageXmlFixtures.exclusions());

            Result tooSmall = new ClassCoverageFloorRule(FLOORS, new ShapePin(1, 5))
                    .evaluate(report, none, List.of(GATED));
            assertThat(tooSmall.report())
                    .contains(ClassCoverageFloorRule.CANNOT_MEASURE)
                    .contains("2 class elements, below the committed minimum of 5");

            Result roomToGrow = new ClassCoverageFloorRule(FLOORS, new ShapePin(1, 1))
                    .evaluate(report, none, List.of(GATED));
            assertThat(roomToGrow.clean())
                    .as("growth must never fail — the pin is a floor on the measurement, not a match")
                    .isTrue();
        }

        @Test
        @DisplayName("a measurement-validity failure suppresses coverage verdicts rather than mixing them in")
        void cannotMeasureShortCircuitsTheFloor() {
            // Verdicts derived from an input the guard has just declared untrustworthy would be
            // noise at best and misleading at worst — including the silences.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/Rotten", 9, 1))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions(),
                    List.of(GATED, new ReactorModule("mod-newcomer", true, false)));

            assertThat(result.report()).contains(ClassCoverageFloorRule.CANNOT_MEASURE);
            assertThat(result.report()).doesNotContain(ClassCoverageFloorRule.BELOW_FLOOR);
            assertThat(result.checkedLine()).isZero();
        }
    }

    @Nested
    @DisplayName("the green path publishes a measurement, not a boolean")
    class GreenPath {

        @Test
        @DisplayName("a clean run reports exact counts (SC-001, SC-005)")
        void cleanRunPublishesCounts() {
            String xml = CoverageXmlFixtures.aggregate(new Group(
                    "mod-a",
                    List.of(
                            Cls.of("io/effective/test/Good", 1, 9, 2, 8),
                            Cls.of("io/effective/test/Excluded", 9, 1, 9, 1),
                            Cls.line("io/effective/test/NoCode", 0, 0))));

            Result result = evaluate(
                    xml,
                    CoverageXmlFixtures.exclusions(
                            "io/effective/test/Excluded\tLINE\tfiled gap",
                            "io/effective/test/Excluded\tBRANCH\tfiled gap"));

            assertThat(result.clean()).isTrue();
            assertThat(result.okLine())
                    .isEqualTo("CLASS_COVERAGE_OK groups=1 classElements=3 checkedLine=1 "
                            + "checkedBranch=1 exclusions=2");
        }

        @Test
        @DisplayName("a FAILED run cannot render an OK line at all")
        void failedRunCannotPublishAnOkLine() {
            // The first version printed it unconditionally, so a run that had just reported
            // CANNOT_MEASURE still emitted "CLASS_COVERAGE_OK groups=0 classElements=0" — a
            // success marker sitting on top of a failed measurement.
            String xml = CoverageXmlFixtures.aggregate(
                    new Group("mod-a", List.of(Cls.line("io/effective/test/Rotten", 9, 1))));

            Result failed = evaluate(xml, CoverageXmlFixtures.exclusions());

            assertThat(failed.clean()).isFalse();
            assertThatThrownBy(failed::okLine)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("refusing to publish an OK line");
        }
    }

    private static AggregateCoverageReport parse(String xml) {
        try {
            return AggregateCoverageReport.parse(
                    new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new AssertionError("fixture failed to parse", e);
        }
    }
}
