package io.effective.retrieval.tests;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 322 — the coverage instrument guards itself.
 *
 * <p>Feature 322's own SC-009 measured that a broken {@code report-aggregate} <b>degrades
 * quietly</b>: the build stays SUCCESS and the report simply contains zero groups. Combined with
 * leg (a) — dropping a module from the aggregator yields SUCCESS with 34 groups instead of 35 —
 * that left every acceptance fact living only in a markdown file. The final review's I5 named the
 * consequence: none of "a module silently falls out of the aggregate", "the LINE limit is re-wired
 * back to a literal", or "a floor is lowered" fails the build today.
 *
 * <p>This test closes that gap by reading the POMs, which is cheap, deterministic and needs no
 * coverage data. <b>It is emphatically not an aggregate coverage gate</b> — FR-006 bans binding any
 * project-level COVEREDRATIO minimum to {@code verify}, and nothing here asserts a coverage ratio.
 * It asserts the <i>shape of the instrument</i>.
 *
 * <p>Feature 322's spec pre-declared "executable test LOC: 0" (TQ-005). That declaration was made
 * before SC-009 measured the quiet-degradation behaviour that makes this guard worth having, and it
 * was corrected rather than honoured — foreclosing a cheap guard on the strength of a number
 * written in advance would be the wrong way round.
 */
class CoverageInstrumentGuardTest {

    private static final Pattern MODULE = Pattern.compile("<module>(.*?)</module>");
    private static final Pattern LINE_MIN = Pattern.compile("<jacoco\\.line\\.minimum>([\\d.]+)</jacoco\\.line\\.minimum>");
    private static final Pattern BRANCH_MIN = Pattern.compile("<jacoco\\.branch\\.minimum>([\\d.]+)</jacoco\\.branch\\.minimum>");

    /** The aggregator module feature 322 added; hosts {@code report-aggregate}. */
    private static final String AGGREGATOR = "retrieval-coverage-aggregate";

    /** The class-floor guard feature 323 added; the only module permitted after the aggregator. */
    private static final String COVERAGE_GUARD = "retrieval-coverage-guard";

    /**
     * Feature 322's committed floor baseline — EVERY reporting module, both counters, resolved
     * (module override, else the parent default). This is the ratchet: a later edit may raise any of
     * these, never lower one.
     *
     * <p>The round-2 Cursor diff gate caught the previous version of this test spot-checking five
     * modules while its display name claimed FR-011 coverage — a drop on any of the other 29 would
     * have passed. Frozen deliberately: if a floor legitimately must fall, changing this map is the
     * visible, reviewable act that records it.
     */
    private static final Map<String, double[]> COMMITTED_FLOORS = Map.ofEntries(
            entry("retrieval-cli", new double[] {0.81, 0.70}),
            entry("retrieval-cluster-api", new double[] {1.00, 0.50}),
            entry("retrieval-cluster-core", new double[] {0.94, 0.83}),
            entry("retrieval-core-api", new double[] {0.84, 0.68}),
            entry("retrieval-core-runtime", new double[] {0.91, 0.75}),
            entry("retrieval-graph-snapshot", new double[] {0.85, 0.75}),
            entry("retrieval-index-lucene", new double[] {0.93, 0.80}),
            entry("retrieval-java-parse", new double[] {0.96, 0.86}),
            entry("retrieval-mcp", new double[] {0.85, 0.68}),
            entry("retrieval-plugin-annotation-entrypoint", new double[] {0.85, 0.66}),
            entry("retrieval-plugin-entrypoint-xml", new double[] {0.89, 0.76}),
            entry("retrieval-plugin-freemarker", new double[] {0.86, 0.66}),
            entry("retrieval-plugin-java-source", new double[] {0.91, 0.78}),
            entry("retrieval-plugin-javadoc", new double[] {0.92, 0.76}),
            entry("retrieval-plugin-javascript", new double[] {0.89, 0.75}),
            entry("retrieval-plugin-jpa-hibernate", new double[] {0.93, 0.76}),
            entry("retrieval-plugin-lexical-join", new double[] {0.98, 0.85}),
            // Feature 350: measured LINE 87.17% / BRANCH 70.07%, floored DOWN to 0.87 / 0.70 as the
            // convention requires. A module absent from THIS map escapes the ratchet entirely
            // (floorsAreRaiseOnly iterates it), so adding the aggregator dependency alone would
            // have left the new module ungated while every gate reported green.
            entry("retrieval-plugin-jaxrs", new double[] {0.87, 0.70}),
            entry("retrieval-plugin-liquibase", new double[] {0.94, 0.81}),
            entry("retrieval-plugin-markdown", new double[] {0.96, 0.86}),
            entry("retrieval-plugin-maven", new double[] {0.87, 0.70}),
            entry("retrieval-plugin-mybatis", new double[] {0.88, 0.71}),
            entry("retrieval-plugin-ofbiz-entity", new double[] {0.92, 0.83}),
            entry("retrieval-plugin-ofbiz-testdef", new double[] {0.96, 0.83}),
            entry("retrieval-plugin-properties", new double[] {0.90, 0.68}),
            entry("retrieval-plugin-scheduling", new double[] {0.86, 0.63}),
            entry("retrieval-plugin-spring-beans", new double[] {0.88, 0.72}),
            entry("retrieval-plugin-spring-data-jpa", new double[] {0.87, 0.75}),
            entry("retrieval-plugin-spring-security", new double[] {0.91, 0.72}),
            entry("retrieval-plugin-sql-schema", new double[] {0.93, 0.77}),
            entry("retrieval-plugin-struts-xml", new double[] {0.93, 0.72}),
            entry("retrieval-plugin-tests-junit", new double[] {0.93, 0.81}),
            entry("retrieval-plugin-web-xml", new double[] {0.90, 0.75}),
            entry("retrieval-plugin-xml-fallback", new double[] {0.91, 0.73}),
            entry("retrieval-review-llm", new double[] {0.97, 0.81}));

    /**
     * Feature 323's reactor-wide CLASS floors, frozen here for the same reason 322 froze the BUNDLE
     * floors in this file: <b>a lowered floor is a silently weakened gate.</b>
     *
     * <p>The class floor lives as a constant inside `retrieval-coverage-guard`, so lowering it makes
     * some exclusion entries stale — but a single commit that lowers the floor <i>and</i> deletes
     * the newly-stale entries is perfectly green, and nothing else in the reactor would object. The
     * new gate was the only unprotected floor in the project until this pin; the final review found
     * it. Raising is allowed; lowering requires editing this line, which is the visible, reviewable
     * act that records it.
     */
    private static final double CLASS_LINE_FLOOR = 0.50;

    private static final double CLASS_BRANCH_FLOOR = 0.50;

    /**
     * Feature 323's reactor-shape pin, ratcheted for the same reason as the floors — and it matters
     * more than they do. The floors decide whether the coverage is good enough; the shape pin
     * decides whether a measurement <i>happened</i>. Lowering it to {@code ShapePin(1, 1)} is a
     * green, silent change that re-opens the zero-group quiet degradation feature 322 measured.
     */
    private static final int CLASS_MIN_GROUPS = 35;

    private static final int CLASS_MIN_ELEMENTS = 1430;

    /** Parent defaults at the time of feature 322 (LINE added by 322, BRANCH by 281). */
    private static final double PARENT_LINE_DEFAULT = 0.81;

    private static final double PARENT_BRANCH_DEFAULT = 0.50;

    @Test
    @DisplayName("BOTH check limits resolve through their properties, never a literal (FR-001)")
    void checkLimitsArePropertyBacked() {
        String parent = readPom(projectRoot().resolve("pom.xml"));
        // BRANCH is asserted alongside LINE because the round-2 review found the asymmetry: the
        // BRANCH indirection carries all 34 feature-281 floors plus the three this feature closed,
        // and re-wiring it to a literal would un-bind every one of them with all tests still green.
        assertLimitUsesProperty(parent, "LINE", "${jacoco.line.minimum}");
        assertLimitUsesProperty(parent, "BRANCH", "${jacoco.branch.minimum}");
        assertThat(parent).contains("<jacoco.line.minimum>").contains("<jacoco.branch.minimum>");
    }

    private static void assertLimitUsesProperty(String parentPom, String counter, String expected) {
        Matcher limit = Pattern.compile(
                        "<counter>" + counter + "</counter>\\s*<value>COVEREDRATIO</value>\\s*<minimum>(.*?)</minimum>",
                        Pattern.DOTALL)
                .matcher(parentPom);
        assertThat(limit.find()).as("parent pom declares a %s COVEREDRATIO limit", counter).isTrue();
        assertThat(limit.group(1).trim())
                .as("a literal here silently un-binds every per-module %s floor while help:evaluate "
                        + "still reports the right property value", counter)
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("every gated module is aggregated — a module cannot fall out of the aggregate silently (FR-004)")
    void aggregatorCoversEveryGatedModule() {
        Path root = projectRoot();
        Set<String> gated = new LinkedHashSet<>();
        for (String module : modulesOf(readPom(root.resolve("pom.xml")))) {
            String name = module.substring(module.lastIndexOf('/') + 1);
            if (name.equals(AGGREGATOR)) {
                continue;
            }
            Path pom = root.resolve(module).resolve("pom.xml");
            if (!Files.exists(pom)) {
                continue;
            }
            boolean hasMainJava = Files.isDirectory(root.resolve(module).resolve("src/main/java"));
            boolean skipped = readPom(pom).contains("<jacoco.skip>true</jacoco.skip>");
            if (hasMainJava && !skipped) {
                gated.add(name);
            }
        }
        String aggregatorPom = readPom(root.resolve(AGGREGATOR).resolve("pom.xml"));
        List<String> missing = new ArrayList<>();
        for (String module : gated) {
            if (!aggregatorPom.contains("<artifactId>" + module + "</artifactId>")) {
                missing.add(module);
            }
        }
        assertThat(missing)
                .as("SC-009 leg (a) measured that dropping a module still yields BUILD SUCCESS with "
                        + "34 groups instead of 35, so only this assertion can catch it")
                .isEmpty();
        assertThat(aggregatorPom)
                .as("the cross-module suite's exec is the whole point of the aggregate (FR-013)")
                .contains("<artifactId>retrieval-tests</artifactId>");
        assertThat(gated)
                .as("the reporting-module set feature 322 measured. If you legitimately added a gated "
                        + "module, add it to the aggregator's dependencies AND to COMMITTED_FLOORS — "
                        + "floorsAreRaiseOnly iterates that map, so a module missing from it escapes "
                        + "the ratchet entirely")
                .hasSize(35);
    }

    @Test
    @DisplayName("no committed floor drops below feature 322's baseline — ALL 35 modules (FR-011)")
    void floorsAreRaiseOnly() {
        Path root = projectRoot();
        String parent = readPom(root.resolve("pom.xml"));
        assertThat(valueOf(LINE_MIN, parent)).as("parent LINE default").isGreaterThanOrEqualTo(PARENT_LINE_DEFAULT);
        assertThat(valueOf(BRANCH_MIN, parent)).as("parent BRANCH default (feature 281)").isGreaterThanOrEqualTo(PARENT_BRANCH_DEFAULT);

        // Feature 323's class floors, ratcheted the same way. They are Java constants in another
        // module rather than POM properties, so this reads the source — cheap, and the alternative
        // is the only floor in the project nobody watches.
        // Java comments stripped for the same reason XML comments are elsewhere in this file: a
        // comment mentioning `new Floors(0.50, 0.50)` would otherwise false-fail the
        // exactly-one rule, and one mentioning a lower floor could hide a real second construction.
        String reactorTest = withoutJavaComments(read(root.resolve(COVERAGE_GUARD)
                .resolve("src/test/java/io/effective/retrieval/coverage/ClassCoverageFloorReactorTest.java")));
        Matcher floors = Pattern.compile("new Floors\\(([\\d.]+),\\s*([\\d.]+)\\)").matcher(reactorTest);
        assertThat(floors.find()).as("the class floor is declared as new Floors(line, branch)").isTrue();
        assertThat(Double.parseDouble(floors.group(1)))
                .as("class LINE floor may be raised, never lowered")
                .isGreaterThanOrEqualTo(CLASS_LINE_FLOOR);
        assertThat(Double.parseDouble(floors.group(2)))
                .as("class BRANCH floor may be raised, never lowered")
                .isGreaterThanOrEqualTo(CLASS_BRANCH_FLOOR);
        // The check above reads the FIRST occurrence. The round-2 review found the step-around:
        // leave the constant at 0.50 and construct the rule with `new Floors(0.10, 0.10)` further
        // down — the regex matches the untouched constant, the pin passes, and the applied floor is
        // 0.10. Exactly one declaration is permitted, so there is nothing for a second to shadow.
        // Count the CONSTRUCTION, not the numeric literal and not a fixed substring. The regexes
        // above match only plain decimals, so `new Floors(0.10f, 0.10f)` is invisible to them; a
        // literal `"new Floors("` substring count — the round-3 fold — was in turn evaded by
        // `new Floors (`, `new ClassCoverageFloorRule.Floors(`, or a line break after `new`.
        // Tolerating whitespace and an optional qualifier closes those. It is still a source scan,
        // not a compiler: a construction assembled through a factory or a variable would evade it,
        // and that is stated rather than claimed away.
        assertThat(constructions(reactorTest, "Floors"))
                .as("exactly ONE construction of Floors may appear in the reactor test; a second — "
                        + "including spellings the numeric regex above cannot see, a qualified name, "
                        + "or extra whitespace — would be the floor actually applied while this pin "
                        + "reads the first")
                .isEqualTo(1);

        // Same finding, other half: the ShapePin is what decides whether a measurement happened at
        // all, and it was left unratcheted. Lowering it to ShapePin(1, 1) is green and silent, and
        // re-opens the zero-group quiet degradation this whole feature exists to close.
        Matcher pin = Pattern.compile("new ShapePin\\((\\d+),\\s*(\\d+)\\)").matcher(reactorTest);
        assertThat(pin.find()).as("the reactor shape pin is declared as new ShapePin(groups, classes)").isTrue();
        assertThat(Integer.parseInt(pin.group(1)))
                .as("minimum group count may be raised, never lowered")
                .isGreaterThanOrEqualTo(CLASS_MIN_GROUPS);
        assertThat(Integer.parseInt(pin.group(2)))
                .as("minimum class-element count may be raised, never lowered")
                .isGreaterThanOrEqualTo(CLASS_MIN_ELEMENTS);
        assertThat(constructions(reactorTest, "ShapePin"))
                .as("exactly ONE construction of ShapePin may appear, in any spelling")
                .isEqualTo(1);

        List<String> lowered = new ArrayList<>();
        COMMITTED_FLOORS.forEach((module, baseline) -> {
            String pom = readPom(root.resolve(module).resolve("pom.xml"));
            double line = optionalValue(LINE_MIN, pom).orElse(valueOf(LINE_MIN, parent));
            double branch = optionalValue(BRANCH_MIN, pom).orElse(valueOf(BRANCH_MIN, parent));
            if (line < baseline[0]) {
                lowered.add(module + " LINE " + baseline[0] + " -> " + line);
            }
            if (branch < baseline[1]) {
                lowered.add(module + " BRANCH " + baseline[1] + " -> " + branch);
            }
        });
        assertThat(lowered)
                .as("a lowered floor is a silently weakened gate; raising is always allowed")
                .isEmpty();
        // Not a tautology despite reading like one: it pins the baseline map to the module set
        // asserted in aggregatorCoversEveryGatedModule, so adding a gated module without adding its
        // floor entry cannot pass both tests.
        assertThat(COMMITTED_FLOORS.keySet())
                .as("every gated module carries a frozen floor baseline")
                .hasSize(35);
    }

    @Test
    @DisplayName("the aggregator still BINDS report-aggregate to verify — the quiet-degradation path (SC-009)")
    void aggregatorBindsReportAggregate() {
        Path root = projectRoot();
        // Every other assertion here reads the aggregator's POM from disk, which stays perfectly
        // valid after the module is dropped from the reactor — so all of them would pass while
        // report-aggregate never runs. Same quiet-loss class as SC-009, one level further out.
        List<String> modules = modulesOf(readPom(root.resolve("pom.xml")));
        assertThat(modules)
                .as("the aggregator must be IN the reactor; removing the <module> entry silently "
                        + "stops the aggregate being produced and every other assertion here stays green")
                .contains(AGGREGATOR);
        // Feature 323 appended retrieval-coverage-guard after the aggregator, so the original
        // "aggregator is last" assertion is no longer true. It is replaced by a STRICTLY STRONGER
        // pair, not weakened: the aggregator may be followed by exactly one module, and that module
        // must declare the aggregator as a dependency. The dependency IS the ordering mechanism —
        // this test's own note above says so — and 323 needs it to survive the parallel reactor
        // (-T 1C), where <modules> position guarantees nothing at all.
        assertThat(modules.get(modules.size() - 2))
                .as("the aggregator is second-to-last: everything that produces a jacoco.exec runs "
                        + "before it, and only the coverage guard runs after it")
                .isEqualTo(AGGREGATOR);
        assertThat(modules.get(modules.size() - 1))
                .as("the coverage guard (feature 323) is the ONLY module permitted after the "
                        + "aggregator — it is the one module that reads the aggregate's output")
                .isEqualTo(COVERAGE_GUARD);
        String guardPom = readPom(root.resolve(COVERAGE_GUARD).resolve("pom.xml"));
        Matcher guardDependsOnAggregator = Pattern.compile(
                        "<dependency>(?:(?!</dependency>).)*<artifactId>" + AGGREGATOR
                                + "</artifactId>(?:(?!</dependency>).)*</dependency>",
                        Pattern.DOTALL)
                .matcher(guardPom);
        assertThat(guardDependsOnAggregator.find())
                .as("the guard MUST declare the aggregator as a dependency. This is the actual "
                        + "ordering mechanism; drop it and the guard can build before the aggregate "
                        + "exists, which under fail-closed reads as CANNOT_MEASURE on a green tree")
                .isTrue();
        assertThat(guardDependsOnAggregator.group())
                .as("as a pom-type dependency — the aggregator has no jar to resolve")
                .contains("<type>pom</type>");
        String pom = readPom(root.resolve(AGGREGATOR).resolve("pom.xml"));
        assertThat(pom)
                .as("SC-009 leg (c) measured that a report-aggregate with nothing to do leaves the "
                        + "build SUCCESS with a zero-group report. Deleting the execution outright is "
                        + "the same shape: green build, no aggregate, nobody notices. The round-2 diff "
                        + "gate caught this test not covering the very failure that justified it.")
                .contains("<goal>report-aggregate</goal>");
        Matcher execution = Pattern.compile(
                        "<execution>(?:(?!</execution>).)*<goal>report-aggregate</goal>(?:(?!</execution>).)*</execution>",
                        Pattern.DOTALL)
                .matcher(pom);
        assertThat(execution.find()).as("report-aggregate lives in an <execution>").isTrue();
        assertThat(execution.group())
                .as("bound to verify, so a full reactor build always regenerates the aggregate")
                .contains("<phase>verify</phase>");
    }

    @Test
    @DisplayName("the aggregator stays green with no escape hatch (FR-014)")
    void aggregatorHasNoEscapeHatch() {
        Path root = projectRoot();
        Path aggregator = root.resolve(AGGREGATOR);
        String pom = readPom(aggregator.resolve("pom.xml"));
        assertThat(pom)
                .as("keeping the aggregator green MUST rely on it having no classes, not on a skip")
                .doesNotContain("<jacoco.skip>true</jacoco.skip>");
        assertThat(pom).doesNotContain("<profiles>");
        // O1: the aggregator POM calls default (compile) scope load-bearing — nothing asserted it.
        // A <scope> or <optional> on any of the 35 deps changes what report-aggregate can see.
        Matcher deps = Pattern.compile("<dependencies>(.*?)</dependencies>", Pattern.DOTALL).matcher(pom);
        assertThat(deps.find()).as("aggregator declares dependencies").isTrue();
        assertThat(deps.group(1))
                .as("all 35 aggregator dependencies stay at default compile scope — that scope is "
                        + "inside every filter JaCoCo applies to class and exec inputs")
                .doesNotContain("<scope>")
                .doesNotContain("<optional>");
        assertThat(pom).doesNotContain("<id>jacoco-check</id>");

        // Feature 323: the guard module is a NEW opportunity for exactly the escape 281 and 322
        // audited against, plus two of its own. It stays green the same way the aggregator does —
        // by having no main classes for the inherited jacoco-check to gate.
        // Read WITHOUT comments. These POMs carry long explanatory blocks that name the very
        // constructs being banned — the first run of this assertion failed on the guard POM's own
        // comment explaining why it sets no <argLine>. An escape-hatch audit must read
        // configuration, not prose, or it fires on the documentation that prevents the escape.
        //
        // Named distinctly from the `guardPom` local in aggregatorBindsReportAggregate — they are
        // in different methods and the compiler has never had a problem with it, but the two hunks
        // sit adjacent in the diff, and two independent diff reviews read them as one redeclared
        // variable. A name that says what it holds costs nothing and stops re-litigating it.
        String guardPomWithoutComments =
                readPom(root.resolve(COVERAGE_GUARD).resolve("pom.xml"));
        assertThat(guardPomWithoutComments)
                .as("the guard stays green by having no classes, never by a skip")
                .doesNotContain("<jacoco.skip>true</jacoco.skip>")
                .doesNotContain("<profiles>")
                .doesNotContain("<id>jacoco-check</id>");
        assertThat(root.resolve(COVERAGE_GUARD).resolve("src/main"))
                .as("the guard MUST declare no main sources — that absence is the whole reason its "
                        + "own inherited coverage gate is a no-op rather than a suppressed failure")
                .doesNotExist();
        // The trap this repo has already hit once: a module-local surefire <argLine> that omits
        // @{argLine} drops the JaCoCo agent silently and leaves the coverage gate toothless. The
        // guard module sets no argLine at all, which is the only version of this that cannot rot.
        assertThat(guardPomWithoutComments)
                .as("the guard POM must set no <argLine>: one that omits @{argLine} would disable "
                        + "the JaCoCo agent for this module without failing anything")
                .doesNotContain("<argLine>");
        // The reactor check must actually be bound, and bound to verify — at `test` its input does
        // not exist yet, and unbound it is a gate that never runs while every other assertion here
        // stays green. Same quiet-loss class as SC-009.
        Matcher guardExecution = Pattern.compile(
                        "<execution>(?:(?!</execution>).)*<id>class-coverage-floor</id>"
                                + "(?:(?!</execution>).)*</execution>",
                        Pattern.DOTALL)
                .matcher(guardPomWithoutComments);
        assertThat(guardExecution.find())
                .as("the guard declares the class-coverage-floor surefire execution")
                .isTrue();
        assertThat(guardExecution.group())
                .as("bound to verify, running the reactor test, and never skipped")
                .contains("<phase>verify</phase>")
                .contains("ClassCoverageFloorReactorTest")
                .doesNotContain("<skip>")
                // Surefire defaults failIfNoTests to FALSE, so an execution whose include pattern
                // matches nothing is a silent no-op. Without this, deleting or renaming the reactor
                // test turns the whole class floor off and leaves the build green — a gate with an
                // off switch, inside the feature built to remove exactly that.
                .contains("<failIfNoTests>true</failIfNoTests>");
        assertThat(guardPomWithoutComments)
                .as("a plugin-level or POM-level skip would disable BOTH surefire executions at "
                        + "once, which the per-execution assertion above cannot see")
                .doesNotContain("<skip>")
                .doesNotContain("<skipTests>");
        // The include pattern is a FILENAME. Grepping this POM for the class name proves nothing
        // about the file's existence — that string survives `git rm` of the test untouched.
        assertThat(root.resolve(COVERAGE_GUARD)
                        .resolve("src/test/java/io/effective/retrieval/coverage/ClassCoverageFloorReactorTest.java"))
                .as("the reactor test the verify-bound execution names must actually exist; if it is "
                        + "deleted or renamed the gate silently measures nothing")
                .exists();

        // The same escapes checked across every module, not just the aggregator: only the parent may
        // declare the jacoco-check execution id, and a module-level profile could carry a lower floor
        // that optionalValue would never see (evidence.md §9).
        for (String module : COMMITTED_FLOORS.keySet()) {
            String modulePom = readPom(root.resolve(module).resolve("pom.xml"));
            assertThat(modulePom)
                    .as("%s must not redefine the jacoco-check execution", module)
                    .doesNotContain("<id>jacoco-check</id>");
            assertThat(modulePom)
                    .as("%s must not carry a profile — a default-active one could declare a lower "
                            + "floor further down the POM than the value this guard reads", module)
                    .doesNotContain("<profiles>");
        }

        // O3: the parent execution itself. <phase>none</phase> or a parent-level jacoco.skip
        // disables all 34 gates at once — the round-2 finding one level up.
        String parent = readPom(root.resolve("pom.xml"));
        Matcher check = Pattern.compile(
                        "<execution>(?:(?!</execution>).)*<id>jacoco-check</id>(?:(?!</execution>).)*</execution>",
                        Pattern.DOTALL)
                .matcher(parent);
        assertThat(check.find()).as("parent declares the jacoco-check execution").isTrue();
        assertThat(check.group())
                .as("the gate must stay bound to verify")
                .contains("<phase>verify</phase>");
        assertThat(parent)
                .as("a parent-level jacoco.skip would disable every module's gate")
                .doesNotContain("<jacoco.skip>true</jacoco.skip>");
        assertThat(Files.exists(aggregator.resolve("src")))
                .as("no src/ is what makes the inherited jacoco-check a no-op")
                .isFalse();
    }

    private static java.util.OptionalDouble optionalValue(Pattern property, String pom) {
        Matcher m = property.matcher(pom);
        return m.find() ? java.util.OptionalDouble.of(Double.parseDouble(m.group(1))) : java.util.OptionalDouble.empty();
    }

    private static double valueOf(Pattern property, String pom) {
        Matcher m = property.matcher(pom);
        assertThat(m.find()).as("property %s present", property.pattern()).isTrue();
        return Double.parseDouble(m.group(1));
    }

    private static List<String> modulesOf(String pom) {
        List<String> out = new ArrayList<>();
        Matcher m = MODULE.matcher(pom);
        while (m.find()) {
            out.add(m.group(1).trim());
        }
        return out;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Reads a POM as <b>configuration</b>: comments stripped, always.
     *
     * <p>Two independent defects made this the only safe way to read a POM here, and they point in
     * opposite directions. Feature 323's first run <b>false-failed</b>: the guard POM documents why
     * it sets no {@code <argLine>}, and the assertion banning {@code <argLine>} matched that
     * sentence — an audit that reads prose as configuration punishes the documentation that
     * prevents the escape. Its round-4 review then found the <b>false-pass</b> twin: every
     * {@code <jacoco.*.minimum>} read here takes the FIRST regex match, so commenting the old value
     * out above a lowered one — the natural way to record a change — left the ratchet reading the
     * commented figure while Maven applied the live one. A silently lowered gate on a green build.
     *
     * <p>So every read goes through here. Not "the reads that seemed to need it": the same idiom
     * has now been found in four separate places in this file, and a rule with exceptions is a rule
     * that will grow a fifth.
     */
    private static String readPom(Path path) {
        return withoutXmlComments(read(path));
    }

    /** Counts `new [Qualifier.]Type(` allowing arbitrary whitespace and an optional qualifier. */
    private static int constructions(String source, String simpleTypeName) {
        Matcher construction = Pattern.compile(
                        "\\bnew\\s+(?:[A-Za-z_$][A-Za-z0-9_$]*\\s*\\.\\s*)*" + simpleTypeName + "\\s*\\(")
                .matcher(source);
        int count = 0;
        while (construction.find()) {
            count++;
        }
        return count;
    }

    /** Strips block and line comments so a pin cannot be fooled — or tripped — by prose. */
    private static String withoutJavaComments(String source) {
        // Replaced with a SPACE, not deleted: `new/*x*/Floors(` is legal Java and would otherwise
        // collapse to `newFloors(`, hiding a second construction from the count. Contrived rather
        // than idiomatic, but this feature has now shipped five defects of the shape "the fix was
        // applied to the obvious case only".
        return source.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", " ");
    }

    /** Raw text with XML comments removed. Prefer {@link #readPom}, which always applies it. */
    private static String withoutXmlComments(String pom) {
        return Pattern.compile("<!--.*?-->", Pattern.DOTALL).matcher(pom).replaceAll("");
    }

    /**
     * Repo root from either the reactor root or the {@code retrieval-tests} module directory, which
     * are the two working directories Surefire and a root-level run actually use. An IDE run
     * configuration with some other working directory would not resolve — acceptable for a POM-shape
     * guard that only ever runs under Maven.
     */
    private static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null && current.getFileName().toString().equals("retrieval-tests")) {
            return current.getParent();
        }
        return current;
    }
}
