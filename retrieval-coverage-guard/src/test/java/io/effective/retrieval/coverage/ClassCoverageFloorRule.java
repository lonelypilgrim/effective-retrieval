package io.effective.retrieval.coverage;

import io.effective.retrieval.coverage.AggregateCoverageReport.ClassCounter;
import io.effective.retrieval.coverage.AggregateCoverageReport.Counter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The reactor-wide CLASS-element coverage floor (feature 323, ROADMAP #139).
 *
 * <p>Every class must reach the floor on both counters, measured against the coverage credit the
 * <b>whole</b> test suite gives it. Reading each class against its own module's report instead was
 * refuted by measurement: 91 class elements sit below LINE 0.50 in their own module's report and 71
 * of them (78%) are at or above 0.50 reactor-wide, because another module's tests exercise them.
 *
 * <p>The rule is <b>fail-closed</b>. It establishes that it actually measured a reactor before it
 * applies any floor, because feature 322 measured that a broken aggregation degrades quietly —
 * BUILD SUCCESS, zero groups. "The report exists" proves nothing.
 */
public final class ClassCoverageFloorRule {

    /** Stable markers, one per failure family, so the families cannot silently collapse. */
    public static final String BELOW_FLOOR = "CLASS_COVERAGE_BELOW_FLOOR";
    public static final String STALE_EXCLUSION = "CLASS_COVERAGE_STALE_EXCLUSION";
    public static final String MALFORMED_EXCLUSIONS = "CLASS_COVERAGE_MALFORMED_EXCLUSIONS";
    public static final String CANNOT_MEASURE = "CLASS_COVERAGE_CANNOT_MEASURE";
    /** The success marker. A pass publishes counts; a boolean pass is how a gate stops being one. */
    public static final String OK = "CLASS_COVERAGE_OK";

    /** One reactor module as the guard needs to see it, for the membership check. */
    public record ReactorModule(String artifactId, boolean hasMainSources, boolean jacocoSkip) {

        /**
         * A module is gated iff it has main sources and does not opt out of JaCoCo.
         *
         * <p>The {@code jacocoSkip} carve-out is load-bearing, not cosmetic: {@code
         * retrieval-distribution} and {@code samples/sample-enterprise-app} both set it and are
         * deliberately absent from the aggregate. A membership rule that ignored it would fail on a
         * green tree.
         */
        public boolean gated() {
            return hasMainSources && !jacocoSkip;
        }
    }

    /** How the floor was configured for one run. */
    public record Floors(double line, double branch) {

        public double of(Counter counter) {
            return counter == Counter.LINE ? line : branch;
        }
    }

    /** The minimum reactor shape a measurement must have to be believed. Minimums: growth passes. */
    public record ShapePin(int minGroups, int minClassElements) {}

    /** The outcome: either a clean measurement with counts, or an ordered list of failures. */
    public record Result(List<String> failures, int groups, int classElements, int checkedLine,
                         int checkedBranch, int exclusionsApplied) {

        public boolean clean() {
            return failures.isEmpty();
        }

        /**
         * The one line a green run publishes, so evidence can quote a measurement rather than "it
         * passed".
         *
         * <p>Throws when the run is <b>not</b> clean, and that is the point. The first version of
         * this guard printed the line unconditionally, so a run that had just declared
         * {@code CANNOT_MEASURE} still emitted {@code CLASS_COVERAGE_OK groups=0 classElements=0} —
         * a success marker on a failed measurement, which is worse than printing nothing at all.
         * Making it structurally impossible beats remembering to guard the call site.
         */
        public String okLine() {
            if (!clean()) {
                throw new IllegalStateException(
                        "refusing to publish an OK line for a run with " + failures.size()
                                + " failure(s); a success marker on a failed measurement is how a "
                                + "log reader learns the wrong thing");
            }
            return OK + " groups=" + groups + " classElements=" + classElements
                    + " checkedLine=" + checkedLine + " checkedBranch=" + checkedBranch
                    + " exclusions=" + exclusionsApplied;
        }

        /** The full failure report, markers first, ready to be an assertion message. */
        public String report() {
            return String.join(System.lineSeparator(), failures);
        }
    }

    private final Floors floors;
    private final ShapePin pin;

    public ClassCoverageFloorRule(Floors floors, ShapePin pin) {
        this.floors = floors;
        this.pin = pin;
    }

    /**
     * Applies the floor.
     *
     * @param report  the reactor-wide aggregate, already parsed
     * @param exclusions the committed exclusion list
     * @param modules every module in the reactor, so membership can be checked
     */
    public Result evaluate(
            AggregateCoverageReport report, ClassCoverageExclusions exclusions, List<ReactorModule> modules) {

        List<String> failures = new ArrayList<>();

        // ---- 1. Did we measure a reactor at all? Membership first, then size. -----------------
        //
        // Membership before size on purpose: a NEW module that never enters the aggregate leaves
        // the size pin perfectly satisfied while shipping entirely ungated. That is the most
        // likely way this gate goes quietly vacuous, and a minimum count cannot see it.
        Set<String> groups = new LinkedHashSet<>(report.groupNames());
        List<String> missing = modules.stream()
                .filter(ReactorModule::gated)
                .map(ReactorModule::artifactId)
                .filter(artifactId -> !groups.contains(artifactId))
                .toList();
        if (!missing.isEmpty()) {
            failures.add(CANNOT_MEASURE + ": " + missing.size()
                    + " module(s) produce main classes but are absent from the aggregate, so their "
                    + "classes are ungated and nothing else here would notice: " + missing
                    + ". Add them to retrieval-coverage-aggregate's dependency list — do NOT "
                    + "silence this by excluding classes.");
        }
        if (report.groupNames().size() < pin.minGroups()) {
            failures.add(CANNOT_MEASURE + ": the aggregate carries " + report.groupNames().size()
                    + " groups, below the committed minimum of " + pin.minGroups()
                    + ". A zero- or short-group aggregate leaves the build SUCCESS with nothing "
                    + "measured (feature 322 SC-009), which is why this is a floor and not a log line.");
        }
        if (report.classElementCount() < pin.minClassElements()) {
            failures.add(CANNOT_MEASURE + ": the aggregate carries " + report.classElementCount()
                    + " class elements, below the committed minimum of " + pin.minClassElements()
                    + ". If the reactor genuinely shrank, lower the pin in the same change as the "
                    + "deletion.");
        }

        // ---- 2. Is the exclusion list even well formed? ---------------------------------------
        if (!exclusions.defects().isEmpty()) {
            failures.add(MALFORMED_EXCLUSIONS + ": " + exclusions.defects().size()
                    + " structural defect(s) in the exclusion list:" + System.lineSeparator()
                    + "  " + String.join(System.lineSeparator() + "  ", exclusions.defects()));
        }

        // A guard that cannot trust its inputs must not go on to publish coverage verdicts from
        // them — every "below floor" line it produced would be unreliable, and every silence
        // equally so.
        if (!failures.isEmpty()) {
            return new Result(List.copyOf(failures), report.groupNames().size(),
                    report.classElementCount(), 0, 0, 0);
        }

        // ---- 3. The floor itself. --------------------------------------------------------------
        int checkedLine = 0;
        int checkedBranch = 0;
        int applied = 0;
        List<String> below = new ArrayList<>();
        for (ClassCounter counter : report.classes()) {
            Optional<Double> ratio = counter.ratio();
            if (ratio.isEmpty()) {
                // No code for this counter: the ratio is undefined, so it is out of scope rather
                // than a violation. Treating 0/0 as 0.0 would false-fail every interface.
                continue;
            }
            double floor = floors.of(counter.counter());
            boolean excluded = exclusions.find(counter.className(), counter.counter()).isPresent();
            if (excluded) {
                applied++;
                continue;
            }
            if (counter.counter() == Counter.LINE) {
                checkedLine++;
            } else {
                checkedBranch++;
            }
            if (ratio.get() < floor) {
                below.add(String.format(
                        Locale.ROOT,
                        "  %s %s ratio=%.4f floor=%.2f (%d of %d covered)",
                        counter.className(), counter.counter(), ratio.get(), floor,
                        counter.covered(), counter.total()));
            }
        }
        if (!below.isEmpty()) {
            failures.add(BELOW_FLOOR + ": " + below.size()
                    + " (class, counter) pair(s) are below the floor and not excluded. Write a "
                    + "test, or add a reviewed exclusion entry with a reason:"
                    + System.lineSeparator() + String.join(System.lineSeparator(), below));
        }

        // ---- 4. Is every exclusion still earning its place? ------------------------------------
        //
        // The list is EXACT, not a ceiling. An entry that is no longer needed fails the build, so
        // the list can only shrink by a deliberate edit and can never rot into a standing amnesty.
        List<String> stale = new ArrayList<>();
        for (ClassCoverageExclusions.Entry entry : exclusions.entries()) {
            Optional<ClassCounter> measured = report.counter(entry.className(), entry.counter());
            if (measured.isEmpty()) {
                // Deliberately covers BOTH causes, because the report cannot distinguish them and a
                // diagnostic must not assert the one it guessed. Measured against the real
                // aggregate: JaCoCo emits NO counter element at all for a counter with no code —
                // never a present-but-zero one — so "the class was reduced to an interface" arrives
                // here, not in the zero-total branch below. An earlier version said only "deleted or
                // renamed", which was a false statement about a class that still exists.
                stale.add("  " + entry.className() + " " + entry.counter()
                        + " — the aggregate carries no " + entry.counter() + " counter for this "
                        + "class. Either the class was deleted or renamed, or it no longer has any "
                        + entry.counter().toString().toLowerCase(Locale.ROOT)
                        + " code (a class reduced to an interface, for example). Either way the "
                        + "exclusion is unenforceable and must go");
                continue;
            }
            Optional<Double> ratio = measured.get().ratio();
            if (ratio.isEmpty()) {
                stale.add("  " + entry.className() + " " + entry.counter()
                        + " — this counter now has no code at all, so the ratio is undefined and "
                        + "the pair is out of scope; an exclusion for it is unenforceable");
                continue;
            }
            double floor = floors.of(entry.counter());
            if (ratio.get() >= floor) {
                stale.add(String.format(
                        Locale.ROOT,
                        "  %s %s — now at %.4f, which meets the floor of %.2f. Delete the entry",
                        entry.className(), entry.counter(), ratio.get(), floor));
            }
        }
        if (!stale.isEmpty()) {
            failures.add(STALE_EXCLUSION + ": " + stale.size()
                    + " exclusion entr(y|ies) are no longer needed. This is the good failure — the "
                    + "list shrank:" + System.lineSeparator() + String.join(System.lineSeparator(), stale));
        }

        return new Result(List.copyOf(failures), report.groupNames().size(),
                report.classElementCount(), checkedLine, checkedBranch, applied);
    }
}
