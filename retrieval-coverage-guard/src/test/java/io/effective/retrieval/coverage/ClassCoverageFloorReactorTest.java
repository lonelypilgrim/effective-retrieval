package io.effective.retrieval.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.coverage.ClassCoverageFloorRule.Floors;
import io.effective.retrieval.coverage.ClassCoverageFloorRule.ReactorModule;
import io.effective.retrieval.coverage.ClassCoverageFloorRule.Result;
import io.effective.retrieval.coverage.ClassCoverageFloorRule.ShapePin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.xml.sax.SAXException;

/**
 * The reactor-wide CLASS-element coverage floor, applied to the real aggregate (feature 323,
 * ROADMAP #139).
 *
 * <p><b>This test runs at {@code verify}, not {@code test}</b> — see the {@code
 * class-coverage-floor} surefire execution in this module's POM. Its input is produced by
 * {@code retrieval-coverage-aggregate} at that module's {@code verify} phase, so under a plain
 * {@code mvn test} the aggregate does not exist yet. Binding it to {@code test} would fail a
 * legitimate command, and "skip when the report is absent" is banned: a guard that passes when it
 * cannot measure is the failure feature 322 measured, where a broken aggregation left the build
 * SUCCESS with zero groups.
 *
 * <p>The floor is read <b>reactor-wide</b> rather than per module. That is not a convenience: read
 * per module, 91 class elements sit below LINE 0.50 and 71 of them (78%) are at or above 0.50 once
 * the whole suite is counted, because another module's tests exercise them. A per-module exclusion
 * list would have asserted something false about 71 classes.
 */
class ClassCoverageFloorReactorTest {

    /** Spec FR-004. Both counters, pre-registered with the derivation rule, not chosen post hoc. */
    private static final Floors FLOORS = new Floors(0.50, 0.50);

    /**
     * The minimum shape a measurement must have to be believed.
     *
     * <p>Derived from this feature's own clean verify at the implementation HEAD (spec FR-009), not
     * copied from the orientation figures in the spec: that run reported exactly 35 groups and
     * 1,430 class elements. <b>Minimums, not equalities</b> — the reactor is expected to grow, and
     * growth must never fail the build. A genuine shrink lowers these in the same change as the
     * deletion that caused it.
     *
     * <p>Pinned AT the measured value rather than below it. The first draft left slack (1,400),
     * which would have let tens of class elements disappear while the build stayed green — the
     * membership check would still catch a whole missing module, but not a quietly shrinking one.
     * A pin with slack is a pin that has to be wrong before it speaks.
     */
    private static final ShapePin PIN = new ShapePin(35, 1430);

    /**
     * The widest window in which a `clean verify` could still be running.
     *
     * <p>Deliberately far above any measured build: an independent round-4 run of the full reactor
     * on this machine took <b>73 s</b> (`clean verify`) and 60 s (`verify`). The band is not sized
     * to the build time, it is sized to the asymmetry — being too tight false-fails a slow machine
     * or a loaded CI box, while being too loose only fails to catch a hand-forged nonce, which is
     * already out of scope. An earlier version of this comment justified the value with "~13
     * minutes", which was not measured and was wrong.
     */
    private static final Duration MAX_PLAUSIBLE_BUILD_AGE = Duration.ofHours(6);

    @Test
    @DisplayName("no class sits below the reactor-wide LINE or BRANCH floor without a committed exclusion")
    void everyClassMeetsTheFloor() throws Exception {
        Path aggregateXml = requiredPath(
                "er.coverage.aggregate.xml",
                "the aggregate report. It is produced by retrieval-coverage-aggregate at verify; if "
                        + "this property is unset the guard is running outside the build that "
                        + "produces its input");
        Path rootPom = requiredPath("er.reactor.root.pom", "the reactor root POM");

        assertThat(aggregateXml)
                .as(ClassCoverageFloorRule.CANNOT_MEASURE + ": the aggregate report does not exist "
                        + "at %s. Run a full `./mvnw clean verify` — a partial build never produces "
                        + "it, and this guard fails closed rather than passing on no data",
                        aggregateXml)
                .exists();

        // Freshness, done properly. The FIRST attempt at this asserted only that this module's
        // target/jacoco.exec exists — and the round-2 reviewer defeated it with a live run:
        // `-Djacoco.skip=true` on a non-clean build leaves BOTH the previous run's jacoco.exec and
        // the previous run's aggregate on disk, so the guard published an authoritative-looking
        // measurement from a stale report. Existence proves the agent ran in SOME build. It has to
        // be THIS build, so both inputs are compared against a per-build nonce fixed at reactor
        // start (${maven.build.timestamp}, passed by this module's POM).
        //
        // Consequence, and it is intended: a partial build (`-pl retrieval-coverage-guard`) now
        // fails with CANNOT_MEASURE, because its aggregate genuinely is stale. Run a full verify.
        long buildStarted = buildStartedEpochMillis();
        assertFresh(Path.of("target", "jacoco.exec"), buildStarted,
                "this module's JaCoCo agent output. If it predates the build, the agent did not run "
                        + "(jacoco.skip, or a partial invocation) and nothing here was measured now");
        assertFresh(aggregateXml, buildStarted,
                "the aggregate report. If it predates the build, `report-aggregate` did not run and "
                        + "this is a LEFTOVER report from an earlier build — a stale measurement is "
                        + "not a measurement");

        // A corrupt or truncated report must land in the CANNOT_MEASURE family like every other
        // "the guard could not measure" state. Letting the SAXException propagate would still fail
        // the build, but as a generic test error — which collapses the marker families the whole
        // design rests on, right where a reader most needs them distinguished.
        AggregateCoverageReport report;
        try {
            report = AggregateCoverageReport.parse(aggregateXml);
        } catch (IOException | SAXException unreadable) {
            throw new AssertionError(
                    ClassCoverageFloorRule.CANNOT_MEASURE + ": the aggregate report at "
                            + aggregateXml + " exists but could not be read as a JaCoCo report ("
                            + unreadable + "). Do not silence this by excluding classes — the "
                            + "measurement itself is broken.",
                    unreadable);
        }
        ClassCoverageExclusions exclusions = ClassCoverageExclusions.load(exclusionListPath());
        List<ReactorModule> modules = ReactorModules.of(rootPom);
        assertThat(modules)
                .as(ClassCoverageFloorRule.CANNOT_MEASURE + ": no modules were read from %s", rootPom)
                .isNotEmpty();

        Result result = new ClassCoverageFloorRule(FLOORS, PIN).evaluate(report, exclusions, modules);

        // A pass publishes a measurement. "The build was green" is exactly the evidence feature 322
        // proved worthless for a coverage instrument, so the counts go to stdout AND into evidence.
        // Only on a clean run: okLine() refuses to render otherwise, because an OK marker printed
        // beside a CANNOT_MEASURE failure teaches a log reader the opposite of the truth.
        if (result.clean()) {
            System.out.println(result.okLine());
        }

        assertThat(result.failures())
                .as("%s%n%nFloors: LINE >= %.2f, BRANCH >= %.2f, read across the whole reactor.%n"
                        + "Exclusions: %s",
                        result.report(), FLOORS.line(), FLOORS.branch(), exclusionListPath())
                .isEmpty();

        // Guard against the guard: a report that parsed but carries nothing would satisfy every
        // assertion above by having no classes to violate anything.
        assertThat(result.classElements())
                .as("the aggregate must actually contain the reactor's classes")
                .isGreaterThanOrEqualTo(PIN.minClassElements());
        assertThat(result.checkedLine() + result.checkedBranch())
                .as("and the floor must actually have been applied to them")
                .isGreaterThan(PIN.minClassElements());
    }

    private static Path exclusionListPath() {
        return Path.of("src", "test", "resources", "class-coverage-exclusions.tsv").toAbsolutePath();
    }

    /**
     * The instant this build started — the threshold every input must post-date.
     *
     * <p>Passed in by this module's POM from {@code ${maven.build.timestamp}}, which Maven fixes
     * once at <b>reactor</b> start, and then <b>sanity-banded</b>. The band is not decoration: a
     * command-line {@code -D} of the same name wins over surefire's {@code systemPropertyVariables}
     * in the fork, and round 3 demonstrated that
     * {@code -Djacoco.skip=true -Der.build.started=19700101000000} restored the exact stale-report
     * pass this check exists to prevent — a second silent off switch, added by the fix for the
     * first one.
     *
     * <p>An earlier attempt derived the floor from {@code ProcessHandle.current().parent()} instead,
     * on the theory that no {@code -D} can move the Maven JVM's start time. It <b>false-failed the
     * whole build</b>: on macOS the parent's start instant is not readable, so it fell back to the
     * surefire fork's own start — which is 18 ms <i>after</i> this module's {@code jacoco.exec} was
     * written, because the fork is created for the {@code verify} phase that runs afterwards. That
     * is the fourth consecutive fold in this feature to introduce the defect it was fixing, and it
     * is why the threshold is now a value with a stated, testable meaning rather than a clever one.
     *
     * <p><b>What the band does and does not defend.</b> It rejects a value in the future and one
     * older than {@link #MAX_PLAUSIBLE_BUILD_AGE}, which closes every *accidental* staleness path —
     * {@code jacoco.skip}, a partial invocation, a leftover report — and the obvious spoof. It does
     * not defend against someone hand-crafting a plausible recent timestamp, and it is not meant
     * to: that person can equally delete this assertion. FR-010a is about switches that disable the
     * gate <i>silently</i>, and a deliberately forged nonce is not one.
     */
    private static long buildStartedEpochMillis() {
        String stamp = System.getProperty("er.build.started");
        assertThat(stamp)
                .as(ClassCoverageFloorRule.CANNOT_MEASURE + ": system property `er.build.started` "
                        + "is unset or malformed, so the guard cannot tell this build's outputs "
                        + "from a previous build's leftovers")
                .isNotNull()
                .matches("\\d{14}");
        long declared = LocalDateTime.parse(stamp, DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli();
        long now = System.currentTimeMillis();
        assertThat(declared)
                .as(ClassCoverageFloorRule.CANNOT_MEASURE + ": `er.build.started` is %s, which is "
                        + "not a plausible start time for a build running now (%s). A back-dated or "
                        + "future nonce would let a stale aggregate pass as a fresh measurement.",
                        Instant.ofEpochMilli(declared), Instant.ofEpochMilli(now))
                .isLessThanOrEqualTo(now)
                .isGreaterThanOrEqualTo(now - MAX_PLAUSIBLE_BUILD_AGE.toMillis());
        return declared;
    }

    private static void assertFresh(Path path, long buildStarted, String what) {
        long modified;
        try {
            modified = Files.getLastModifiedTime(path).toMillis();
        } catch (IOException unreadable) {
            throw new AssertionError(
                    ClassCoverageFloorRule.CANNOT_MEASURE + ": cannot stat " + path.toAbsolutePath(),
                    unreadable);
        }
        assertThat(modified)
                .as(ClassCoverageFloorRule.CANNOT_MEASURE + ": %s was last written at %s, before "
                        + "this build started at %s. It is %s",
                        path.toAbsolutePath(), Instant.ofEpochMilli(modified),
                        Instant.ofEpochMilli(buildStarted), what)
                .isGreaterThanOrEqualTo(buildStarted);
    }

    private static Path requiredPath(String property, String what) {
        String value = System.getProperty(property);
        assertThat(value)
                .as(ClassCoverageFloorRule.CANNOT_MEASURE + ": system property `%s` is unset, so "
                        + "the guard cannot locate %s", property, what)
                .isNotNull();
        return Path.of(value);
    }
}
