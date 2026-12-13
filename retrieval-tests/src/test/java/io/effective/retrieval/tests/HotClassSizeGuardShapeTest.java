package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asserts, from outside the module it protects, that the feature-324 size ratchet has not been
 * switched off.
 *
 * <p><strong>Why this cannot live in the carrier.</strong> A gate cannot certify that it has not
 * been disabled. Grepping {@code retrieval-size-guard/pom.xml} for the ratchet class name still
 * passes after the test file is deleted, because the string in the POM survives untouched — so the
 * assertion that the <em>source file exists</em> has to be made somewhere the deletion does not
 * reach. Feature 323 established this reasoning for the coverage guard.
 *
 * <p><strong>Why this is a sibling of {@code CoverageInstrumentGuardTest} rather than part of
 * it.</strong> That class's subject is coverage-instrument truth. Folding a size ratchet into it
 * would leave one class asserting two unrelated build properties, and a reader of either would have
 * to disentangle them.
 */
class HotClassSizeGuardShapeTest {

    private static final String CARRIER = "retrieval-size-guard";
    private static final String RATCHET_EXECUTION = "hot-class-size-ratchet";
    private static final String RATCHET_TEST =
            CARRIER + "/src/test/java/io/effective/retrieval/size/HotClassSizeRatchetTest.java";
    private static final String INVENTORY =
            CARRIER + "/src/test/resources/hot-class-size-pins.tsv";

    /**
     * The FR-001 roster, spelled literally here and not imported from the carrier.
     *
     * <p>This is the third independent place the roster is written down, and the reason is a
     * defect the plan gate found: the carrier's in-code roster and its inventory can be shrunk
     * <em>together</em>, leaving a self-consistent pair and a green build over a file nobody
     * measures. Un-tracking a file now requires editing this file too, in a different module.
     */
    /**
     * The roster as a list of {@code path\tmetric} PAIRS, not a product of files and metrics.
     *
     * <p>Feature 330 pinned {@code CONSTRUCTORS} on {@code RetrievalService} alone. The previous
     * shape here asserted a product of tracked paths and metrics, which admits only two
     * outcomes once a third metric exists: either the assertion fails, or {@code CONSTRUCTORS} is
     * added to {@code METRICS} and the inventory is forced to carry arity pins on the CLI and MCP
     * entry points as well — scope feature 330's SC-007 explicitly rejects. Letting a test's data
     * shape dictate what the build freezes is the wrong way round, so the product is gone.
     */
    private static final List<String> TRACKED_PAIRS = List.of(
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/RetrievalService.java\tLINES",
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/RetrievalService.java\tPUBLIC_METHODS",
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/RetrievalService.java\tCONSTRUCTORS",
            "retrieval-cli/src/main/java/io/effective/retrieval/cli/JavaRetrievalCli.java\tLINES",
            "retrieval-cli/src/main/java/io/effective/retrieval/cli/JavaRetrievalCli.java\tPUBLIC_METHODS",
            "retrieval-mcp/src/main/java/io/effective/retrieval/mcp/McpServerMain.java\tLINES",
            "retrieval-mcp/src/main/java/io/effective/retrieval/mcp/McpServerMain.java\tPUBLIC_METHODS",
            // Feature 331 (ROADMAP #143): LINES only. IndexingCoordinator was unobserved by every
            // gate while it carried an 804-line method; the pin freezes the post-decomposition size.
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/index/IndexingCoordinator.java\tLINES");

    /** Feature 330 FR-008: the note that must ride on the arity row so a pin raise is not silent. */
    private static final String ARITY_NOTE =
            "default injection seam is a with* setter; a new constructor is a reviewed inventory raise";

    @Test
    @DisplayName("the carrier is in the reactor and is NOT in the last two positions (plan D2)")
    void carrierIsInTheReactorButNeverLast() {
        List<String> modules = modulesOf(readPom(projectRoot().resolve("pom.xml")));

        assertThat(modules)
                .as("removing the <module> entry silently stops the size gate running while every "
                        + "other assertion in this class still passes")
                .contains(CARRIER);

        int position = modules.indexOf(CARRIER);
        assertThat(position)
                .as("the last two positions belong to retrieval-coverage-aggregate and "
                        + "retrieval-coverage-guard, which CoverageInstrumentGuardTest pins; "
                        + "moving this module there breaks that test")
                .isLessThan(modules.size() - 2);
        assertThat(position)
                .as("declared early so the cheapest check in the build fails within seconds "
                        + "rather than after the whole reactor — a fail-fast tendency, not a "
                        + "guarantee, since -T 1C orders by the dependency graph alone")
                .isLessThan(5);
    }

    @Test
    @DisplayName("the carrier has no src/main/java — the jacoco no-op and the gated-34 count")
    void carrierHasNoProductionSources() {
        Path main = projectRoot().resolve(CARRIER).resolve("src/main/java");

        assertThat(Files.exists(main))
                .as("with no classes the inherited jacoco-check is a legitimate no-op; adding "
                        + "production Java here would ALSO break "
                        + "CoverageInstrumentGuardTest's gated.hasSize(34), which counts modules "
                        + "that have src/main/java")
                .isFalse();
    }

    @Test
    @DisplayName("the ratchet execution exists and carries failIfNoTests=true (FR-009)")
    void ratchetExecutionFailsClosed() {
        String pom = readPom(projectRoot().resolve(CARRIER).resolve("pom.xml"));

        Matcher execution = Pattern.compile(
                        "<execution>(?:(?!</execution>).)*<id>" + RATCHET_EXECUTION
                                + "</id>(?:(?!</execution>).)*</execution>",
                        Pattern.DOTALL)
                .matcher(pom);
        assertThat(execution.find())
                .as("the dedicated execution is what runs the gate; without it the ratchet test "
                        + "is merely one more excluded file")
                .isTrue();

        String block = execution.group();
        assertThat(block)
                .as("surefire defaults failIfNoTests to FALSE, so deleting or renaming the ratchet "
                        + "test would leave this execution matching zero classes, printing "
                        + "nothing, and the build green with the freeze measuring nothing — the "
                        + "exact bug feature 323 shipped once")
                .contains("<failIfNoTests>true</failIfNoTests>");
        assertThat(block)
                .as("the execution must actually run the ratchet, not inherit a wider include")
                .contains("HotClassSizeRatchetTest");
        assertThat(block)
                .as("the reactor root is injected here; without it the gate cannot resolve the "
                        + "tracked paths at all")
                .contains("<er.reactor.root>");
        // The phase binding is as load-bearing as failIfNoTests and was missing from the first
        // version of this test. Unbinding the execution (<phase>none</phase>) makes the ratchet run
        // ZERO times rather than once — because default-test excludes it — while every other
        // assertion here, failIfNoTests included, still passes: the flag lives inside an execution
        // that never fires. Found by the final review, which also named the shape: this class had
        // copied the failIfNoTests half of CoverageInstrumentGuardTest:393-407 and dropped the rest,
        // which is the same partial-fix pattern evidence §8 records as 323's root cause.
        assertThat(block)
                .as("an unbound execution runs zero times and takes the whole freeze with it")
                .contains("<phase>test</phase>");
    }

    @Test
    @DisplayName("the carrier POM declares no skip switch and no profile (parity with 323)")
    void carrierDeclaresNoSkipSwitch() {
        String pom = readPom(projectRoot().resolve(CARRIER).resolve("pom.xml"));

        // Each of these turns the gate off while leaving every structural assertion above intact.
        // A profile is the worst of the three because it can be default-active and is easy to read
        // past. CoverageInstrumentGuardTest:393-407 bans the same set for the coverage guard.
        assertThat(pom)
                .as("<skip> disables surefire and the freeze with it")
                .doesNotContain("<skip>");
        assertThat(pom)
                .as("<skipTests> is the other spelling of the same off switch")
                .doesNotContain("<skipTests>");
        assertThat(pom)
                .as("a default-active profile can disable the gate without any line here looking "
                        + "wrong")
                .doesNotContain("<profiles>");
    }

    @Test
    @DisplayName("the carrier declares no module-local argLine (the JaCoCo agent trap)")
    void carrierDeclaresNoArgLine() {
        String pom = readPom(projectRoot().resolve(CARRIER).resolve("pom.xml"));

        assertThat(pom)
                .as("a module-local surefire <argLine> that omits @{argLine} silently drops the "
                        + "JaCoCo agent and makes the coverage gate toothless for this module")
                .doesNotContain("<argLine>");
    }

    @Test
    @DisplayName("the ratchet test SOURCE FILE exists — the assertion a POM grep cannot make")
    void ratchetTestSourceFileExists() {
        assertThat(Files.isRegularFile(projectRoot().resolve(RATCHET_TEST)))
                .as("the POM's include pattern is a string that survives the file's deletion "
                        + "untouched, so only a filesystem check can catch the deletion")
                .isTrue();
    }

    @Test
    void sourceExistenceCheckRejectsADeletedGuard(@TempDir Path root) throws IOException {
        Path source = root.resolve(CARRIER).resolve("src/test/java/io/effective/retrieval/size/RequiredGuard.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class RequiredGuard {}\n");
        assertGuardSourcesExist(root, List.of("RequiredGuard"));
        Files.delete(source);
        assertThatThrownBy(() -> assertGuardSourcesExist(root, List.of("RequiredGuard")))
                .isInstanceOf(AssertionError.class).hasMessageContaining("RequiredGuard");
    }

    @Test
    void registrationCheckRejectsARemovedGuardInclude(@TempDir Path root) throws IOException {
        Path pom = root.resolve(CARRIER).resolve("pom.xml");
        Files.createDirectories(pom.getParent());
        String xml = "<project><execution><id>hot-class-size-ratchet</id>"
                + "<configuration><includes><include>**/RequiredGuard.java</include>"
                + "</includes></configuration></execution></project>";
        Files.writeString(pom, xml);
        assertRatchetIncludes(root, List.of("RequiredGuard"));
        Files.writeString(pom, xml.replace("<include>**/RequiredGuard.java</include>", ""));
        assertThatThrownBy(() -> assertRatchetIncludes(root, List.of("RequiredGuard")))
                .isInstanceOf(AssertionError.class).hasMessageContaining("RequiredGuard");
    }

    /**
     * Feature 357 (final review I2). {@code failIfNoTests} is per-EXECUTION, not per-include: the
     * {@code hot-class-size-ratchet} execution already matches two other classes, so deleting or
     * renaming the test-only-static guard leaves that execution non-empty, {@code failIfNoTests} never
     * fires, and the build stays green with FR-007 enforcing nothing. The POM comment added alongside
     * the include claimed joining that execution preserved "exactly one place where a reactor-reading
     * test can be silently un-run"; it did not, and this is the check that makes it true.
     */
    @Test
    @DisplayName("the test-only-static guard SOURCE FILE exists — the same assertion, for feature 357's guard")
    void testOnlyStaticStateGuardSourceFileExists() {
        Path guard = projectRoot().resolve("retrieval-size-guard/src/test/java/io/effective/retrieval/"
                + "size/TestOnlyStaticStateGuardTest.java");
        assertThat(Files.isRegularFile(guard))
                .as("FR-007's guard is referenced ONLY by a POM include pattern, which survives the "
                        + "file's deletion untouched. Without this check the recurrence guard has the "
                        + "silent off switch it exists to deny everything else.")
                .isTrue();
    }

    @Test
    @DisplayName("every core reactor-reading guard's source file exists")
    void everyReactorReadingGuardSourceFileExists() {
        assertGuardSourcesExist(projectRoot(), REACTOR_READING_GUARDS);
    }

    static void assertGuardSourcesExist(Path root, List<String> guards) {
        for (String guard : guards) {
            Path source = root.resolve(CARRIER)
                    .resolve("src/test/java/io/effective/retrieval/size/" + guard + ".java");
            assertThat(Files.isRegularFile(source))
                    .as("the registered guard source must exist: %s", guard)
                    .isTrue();
        }
    }

    @Test
    @DisplayName("every core reactor-reading guard actually executes all its declared tests")
    void everyReactorReadingGuardActuallyExecutedItsTests() {
        assertGuardsExecuted(REACTOR_READING_GUARDS);
    }

    static void assertGuardsExecuted(List<String> guards) {
        Path reports = projectRoot().resolve(CARRIER).resolve("target/surefire-reports");
        assertThat(Files.isDirectory(reports))
                .as("%s is absent, so this assertion has nothing to read and is certifying "
                        + "nothing. retrieval-tests declares a test-scoped dependency on %s "
                        + "precisely so the reactor cannot run this module first.", reports, CARRIER)
                .isTrue();

        assertReportParseIsComplete(reports);
        Set<String> executed = executedTestNames(reports);
        assertThat(executed)
                .as("no executed test cases found in %s at all", reports)
                .isNotEmpty();

        Set<String> skipped = skippedTestKeys(reports);
        List<String> missing = new ArrayList<>();
        List<String> disabled = new ArrayList<>();
        for (String guard : guards) {
            Path source = projectRoot().resolve(CARRIER)
                    .resolve("src/test/java/io/effective/retrieval/size/" + guard + ".java");
            if (!Files.isRegularFile(source)) {
                continue; // the existence test above owns that failure and names it better
            }
            String text = readRaw(source);
            assertExtractorSeesEveryTestAnnotation(guard, text);
            for (String method : declaredTestMethods(text)) {
                // Two independent checks, because neither alone is sufficient and the DISJUNCTION
                // between them was the hole.
                //
                // (a) POSITIVE evidence of disablement. A skipped case carries the class that owns
                //     it, so this fires on `@Disabled` regardless of what any other class contains.
                //     The previous version asked only "did SOME test of this name run?", and the
                //     reviewer defeated it by adding a same-named test to a sibling class: the
                //     disabled leg was covered by the dummy and the build went green.
                if (skipped.contains(guard + "#" + method)) {
                    disabled.add(guard + "." + method);
                    continue;
                }
                // (b) Absence of any execution. Matched on the BARE name, because surefire's
                //     per-class attribution is unreliable under parallel execution (feature 358) and
                //     a correctly-run method is routinely filed under a sibling class. This is a
                //     weaker check on its own — which is why (a) exists and runs first.
                if (!executed.contains(guard + "#" + method) && !executed.contains(method)) {
                    missing.add(guard + "." + method);
                }
            }
        }

        assertThat(disabled)
                .as("these guard tests were SKIPPED. A leg that does not run enforces nothing, and "
                        + "a skipped case names the class that owns it — so this fires even when a "
                        + "same-named test in another class ran, which is exactly how the earlier "
                        + "name-only check was defeated.")
                .isEmpty();

        assertThat(missing)
                .as("these guard tests are declared in source but did not execute. A guard whose "
                        + "tests are deleted, @Disabled, or otherwise never run enforces nothing "
                        + "while its file, its POM include and failIfNoTests all stay satisfied — "
                        + "feature 360 shipped exactly that for one commit, and its first fix was "
                        + "defeated by a one-line @Disabled.")
                .isEmpty();
    }

    /** Guard classes in the carrier that read the real reactor tree. */
    private static final List<String> REACTOR_READING_GUARDS = List.of(
            "AsyncIndexTempDirReleaseGuardTest",
            "TestOnlyStaticStateGuardTest",
            "SourceControlByteGuardTest",
            "HotClassSizeRatchetTest",
            "EvidencePrecisionRosterTest");

    /**
     * Test-case names surefire recorded as EXECUTED — skipped cases excluded.
     *
     * <p><strong>Parsed by splitting on {@code <testcase}, not by one regex over the file.</strong>
     * The first version matched
     * {@code <testcase\\b[^>]*\\bname="([^"]+)"[^>]*(/>|>(.*?)</testcase>)} under {@code DOTALL},
     * where {@code [^>]*} and {@code (.*?)} can run past the element they started in: a single match
     * would begin at one test case's attributes and end inside a LATER element's body. The
     * {@code <skipped} test was then applied to the wrong element and every case the match
     * swallowed was consumed unseen.
     *
     * <p>It went wrong exactly when a test was skipped — the one condition the assertion exists to
     * detect. On the reviewer's probe it harvested ZERO names from a report holding three cases (2
     * run, 1 skipped) and then reported the two that RAN as not having run. The verdict was right
     * and the diagnosis was wrong, which for a guard is most of the value gone.
     *
     * <p>{@link #assertReportParseIsComplete} is the self-check that would have caught it.
     */
    private static Set<String> executedTestNames(Path reports) {
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Path file : reportFiles(reports)) {
            for (String chunk : testcaseChunks(readRaw(file))) {
                if (chunk.contains("<skipped")) {
                    continue;
                }
                Matcher name = Pattern.compile("\\bname=\"([^\"]+)\"").matcher(chunk);
                if (!name.find()) {
                    continue;
                }
                // Surefire appends the parameter list to a test that takes arguments —
                // `thePredicateReturnsEveryVerdictItClaimsTo(Path)` for a @TempDir parameter.
                // Matching the bare method name is what makes this comparable with the source.
                String raw = name.group(1);
                int args = raw.indexOf('(');
                names.add(args < 0 ? raw : raw.substring(0, args));

                // ALSO keyed by class. Bare names are what survives surefire's per-class
                // misattribution under parallel execution, but they let an identically-named test
                // in a DIFFERENT class stand in for a disabled guard leg — the reviewer built that
                // collision and it worked. Both keys are collected; the check below prefers the
                // qualified one when the guard's own report exists and falls back to the bare name
                // when misattribution has moved the case elsewhere.
                Matcher owner = Pattern.compile("\\bclassname=\"([^\"]+)\"").matcher(chunk);
                if (owner.find()) {
                    String simple = owner.group(1);
                    simple = simple.substring(simple.lastIndexOf('.') + 1);
                    names.add(simple + "#" + (args < 0 ? raw : raw.substring(0, args)));
                }
            }
        }
        return names;
    }

    /**
     * {@code Class#method} keys for every test case surefire recorded as SKIPPED.
     *
     * <p>Positive evidence, and the reason it is separate from the executed set: a skipped case
     * carries its own {@code classname}, so a disabled leg is identifiable no matter what other
     * classes contain. Asking only "did some test of this name run?" is defeated by a same-named
     * test anywhere in the module.
     */
    private static Set<String> skippedTestKeys(Path reports) {
        Set<String> keys = new java.util.LinkedHashSet<>();
        for (Path file : reportFiles(reports)) {
            for (String chunk : testcaseChunks(readRaw(file))) {
                if (!chunk.contains("<skipped")) {
                    continue;
                }
                Matcher name = Pattern.compile("\\bname=\"([^\"]+)\"").matcher(chunk);
                Matcher owner = Pattern.compile("\\bclassname=\"([^\"]+)\"").matcher(chunk);
                if (!name.find() || !owner.find()) {
                    continue;
                }
                String raw = name.group(1);
                int args = raw.indexOf('(');
                String simple = owner.group(1);
                keys.add(simple.substring(simple.lastIndexOf('.') + 1) + "#"
                        + (args < 0 ? raw : raw.substring(0, args)));
            }
        }
        return keys;
    }

    /**
     * The text of each {@code <testcase>} element: from one {@code <testcase} to the next, or to
     * the closing {@code </testsuite>}. Chunking cannot run past an element boundary, which is the
     * property the regex lacked.
     */
    private static List<String> testcaseChunks(String xml) {
        List<String> chunks = new ArrayList<>();
        int at = xml.indexOf("<testcase");
        while (at >= 0) {
            int next = xml.indexOf("<testcase", at + 1);
            int end = next >= 0 ? next : xml.length();
            chunks.add(xml.substring(at, end));
            at = next;
        }
        return chunks;
    }

    private static List<Path> reportFiles(Path reports) {
        try (java.util.stream.Stream<Path> files = Files.list(reports)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".xml")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("could not list " + reports, e);
        }
    }

    /**
     * The parse must account for every {@code <testcase} in every report.
     *
     * <p>This is the assertion that can fail when the parser is wrong, and it is here because the
     * previous parser WAS wrong and nothing said so — the guard went RED for the right reason and
     * named the wrong tests, which reads as a working guard.
     */
    private static void assertReportParseIsComplete(Path reports) {
        int occurrences = 0;
        int skipped = 0;
        int harvested = 0;
        for (Path file : reportFiles(reports)) {
            String xml = readRaw(file);
            int at = xml.indexOf("<testcase");
            while (at >= 0) {
                occurrences++;
                at = xml.indexOf("<testcase", at + 1);
            }
            for (String chunk : testcaseChunks(xml)) {
                if (chunk.contains("<skipped")) {
                    skipped++;
                } else if (Pattern.compile("\\bname=\"([^\"]+)\"").matcher(chunk).find()) {
                    harvested++;
                }
            }
        }
        assertThat(harvested)
                .as("the report parse is losing test cases: %d <testcase occurrences, %d skipped, "
                        + "%d harvested. Every non-skipped case must be accounted for, or the "
                        + "executed-set is incomplete and this guard reports tests that ran as "
                        + "though they had not.", occurrences, skipped, harvested)
                .isEqualTo(occurrences - skipped);
    }

    /**
     * Method names carrying a live {@code @Test}, with block comments removed first.
     *
     * <p><strong>The comment stripper is not string-aware, and that silently lost a guard leg.</strong>
     * {@code AsyncIndexTempDirReleaseGuardTest} contains a comment whose own text quotes a
     * {@code /*}-bearing literal; the stripper treated it as an opening delimiter and swallowed
     * everything to the next {@code *}{@code /}, taking a {@code @Test} with it. The module declares
     * 96 annotations and the extractor returned 95, so feature 358's anti-vacuity floor test was
     * never compared against the executed set and could have been disabled unnoticed.
     *
     * <p>Making the stripper string-aware is the wrong fix — it is a lexer, and this is a test. The
     * right fix is to make the discrepancy LOUD: {@link #assertExtractorSeesEveryTestAnnotation}
     * compares the extractor's count against a plain count of {@code @Test} lines, and fires on
     * exactly this case.
     */
    static List<String> declaredTestMethods(String source) {
        // LINE comments first, then block comments. The construct that defeated the first version
        // is a `//` comment whose text quotes a `/*`, which the block stripper then read as an
        // opening delimiter. Removing line comments first is a real fix rather than a workaround:
        // a `@Test` annotation is never preceded on its own line by `//`, and a truncated URL
        // cannot create or destroy a `@Test`/`void` pairing. The self-check below is what makes
        // that reasoning falsifiable rather than merely plausible.
        String stripped = Pattern.compile("//[^\n]*").matcher(source).replaceAll("");
        stripped = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL)
                .matcher(stripped).replaceAll("");
        Matcher m = Pattern.compile("@Test\\b[\\s\\S]{0,600}?\\bvoid\\s+(\\w+)\\s*\\(")
                .matcher(stripped);
        List<String> methods = new ArrayList<>();
        while (m.find()) {
            methods.add(m.group(1));
        }
        return methods;
    }

    /** Plain count of {@code @Test} lines — the independent number the extractor must match. */
    private static int testAnnotationLines(String source) {
        Matcher m = Pattern.compile("^\\s*@Test\\s*$", Pattern.MULTILINE).matcher(source);
        int count = 0;
        while (m.find()) {
            count++;
        }
        return count;
    }

    private static void assertExtractorSeesEveryTestAnnotation(String guard, String source) {
        assertThat(declaredTestMethods(source).size())
                .as("the @Test extractor sees fewer methods in %s than the file has @Test lines "
                        + "(%d). Something in that file is defeating the block-comment stripper — "
                        + "a `/*` inside a string or a line comment — and the methods it swallowed "
                        + "are invisible to the execution check, so they could be @Disabled with "
                        + "nothing noticing.", guard, testAnnotationLines(source))
                .isEqualTo(testAnnotationLines(source));
    }

    @Test
    @DisplayName("the ratchet execution includes each core reactor-reading guard")
    void ratchetExecutionIncludesEveryReactorReadingGuard() {
        assertRatchetIncludes(projectRoot(), REACTOR_READING_GUARDS);
    }

    static void assertRatchetIncludes(Path root, List<String> guards) {
        String pom = readPom(root.resolve(CARRIER).resolve("pom.xml"));

        Matcher execution = Pattern.compile(
                        "<execution>(?:(?!</execution>).)*<id>" + RATCHET_EXECUTION
                                + "</id>(?:(?!</execution>).)*</execution>",
                        Pattern.DOTALL)
                .matcher(pom);
        assertThat(execution.find()).isTrue();
        String block = execution.group();

        for (String guard : guards) {
            assertThat(block)
                    .as("%s is excluded from default-test because it needs er.reactor.root. If it "
                            + "is also not included HERE it runs zero times, and every assertion "
                            + "inside it becomes decorative.", guard)
                    .contains(guard);
        }
    }

    @Test
    @DisplayName("the inventory carries exactly the eight (path, metric) pairs, not a product (D6/D7; feature 330)")
    void inventoryCarriesExactlyTheRoster() {
        Path inventory = projectRoot().resolve(INVENTORY);
        assertThat(Files.isRegularFile(inventory)).as("the pins must be committed").isTrue();

        List<String> rows = new ArrayList<>();
        // readRaw, not readPom: the inventory is a TSV whose comments are '#', and running an XML
        // comment stripper over it would be a category error even though it happens to be a no-op.
        for (String line : readRaw(inventory).split("\n")) {
            String trimmed = line.strip();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                rows.add(trimmed);
            }
        }

        assertThat(rows)
                .as("eight pins: three files x LINES and PUBLIC_METHODS, CONSTRUCTORS on "
                        + "RetrievalService alone, and LINES on IndexingCoordinator (feature 331). A shorter list means a pair was un-tracked; a "
                        + "longer one means the roster grew without this test being told")
                .hasSize(TRACKED_PAIRS.size());

        for (String pair : TRACKED_PAIRS) {
            assertThat(rows)
                    .as("inventory must pin %s", pair)
                    .anySatisfy(row -> assertThat(row).startsWith(pair + "\t"));
        }

        // Feature 330 FR-008 / SC-006b. The note is what makes a pin raise reviewable: without it a
        // contributor raising CONSTRUCTORS to 5 sees no reminder that the default seam is a with*
        // setter. It is asserted HERE, in another module, for the same reason the roster is: the
        // carrier and its inventory can be edited together into a self-consistent pair.
        // Written as filter-then-assert, NOT anySatisfy with an inner `if`. The first attempt was
        //     anySatisfy(row -> { if (row.contains("\tCONSTRUCTORS\t")) assertThat(row)... })
        // which passes on any row that is NOT the arity row, because the `if` simply does not fire
        // — so the whole assertion held while the note was deleted. Caught by running the sabotage,
        // not by reading it: the guard was certifying its own null, the failure mode features 318,
        // 320 and 327 each hit in a different disguise.
        List<String> arityRows = rows.stream().filter(row -> row.contains("\tCONSTRUCTORS\t")).toList();
        assertThat(arityRows)
                .as("exactly one CONSTRUCTORS row must exist to carry the note")
                .hasSize(1);
        assertThat(arityRows.get(0))
                .as("the CONSTRUCTORS row must carry the FR-008 seam note verbatim, so a pin raise "
                        + "cannot land without the reminder that a with* setter is the default seam")
                .endsWith("\t" + ARITY_NOTE);
    }

    @Test
    @DisplayName("comment-stripping bites in BOTH directions — the 323 defect, controlled")
    void commentStrippingIsProvenNotAssumed() {
        // Direction 1, false PASS: a commented-out setting must not satisfy an assertion about the
        // live configuration. This is the shape feature 323 shipped.
        String commentedOut =
                "<configuration>\n  <!-- <failIfNoTests>true</failIfNoTests> -->\n</configuration>";
        assertThat(stripXmlComments(commentedOut))
                .as("a commented-out failIfNoTests leaves the gate with a silent off switch while "
                        + "a raw-text grep reports it present")
                .doesNotContain("<failIfNoTests>true</failIfNoTests>");

        // Direction 2, false FAILURE: prose describing a banned token must not count as the token.
        // This class failed exactly this way on its first run, against the carrier POM's own
        // comment explaining why no argLine may appear.
        String documentedBan = "<!-- NO <argLine> anywhere in this POM. -->\n<build/>";
        assertThat(stripXmlComments(documentedBan))
                .as("the comment that documents the ban must not trip the ban")
                .doesNotContain("<argLine>");

        // And the live token still survives stripping, so the check is not vacuous.
        assertThat(stripXmlComments("<configuration><argLine>-Xmx1g</argLine></configuration>"))
                .contains("<argLine>");
    }

    private static List<String> modulesOf(String pom) {
        Matcher block = Pattern.compile("<modules>(.*?)</modules>", Pattern.DOTALL).matcher(pom);
        assertThat(block.find()).as("root pom declares <modules>").isTrue();
        List<String> modules = new ArrayList<>();
        Matcher module = Pattern.compile("<module>(.*?)</module>").matcher(block.group(1));
        while (module.find()) {
            String path = module.group(1).trim();
            modules.add(path.substring(path.lastIndexOf('/') + 1));
        }
        return modules;
    }

    /**
     * Reads a POM with XML comments removed.
     *
     * <p><strong>This is not tidiness, and it runs in both directions.</strong> Maven ignores
     * comments, so any assertion made against raw POM text is asking a different question from the
     * one the build answers. In the false-<em>pass</em> direction, a commented-out
     * {@code failIfNoTests} would satisfy {@link #ratchetExecutionFailsClosed} while the live
     * configuration had none — feature 323 shipped exactly that, where a commented-out old floor
     * sitting above a lowered one left the ratchet reading the comment while Maven applied the
     * lowered value. In the false-<em>failure</em> direction, this very class first failed because
     * the carrier POM's comment <em>explaining</em> the argLine ban contains the banned token.
     *
     * <p>Applied to every POM read in this class rather than to the one assertion that exposed it,
     * because 323's root cause was a fix applied to two readers and missed on four more.
     */
    private static String readPom(Path path) {
        return stripXmlComments(readRaw(path));
    }

    static String readRaw(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException("could not read " + path, e);
        }
    }

    private static String stripXmlComments(String xml) {
        return XML_COMMENT.matcher(xml).replaceAll("");
    }

    private static final Pattern XML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null
                && current.getFileName().toString().equals("retrieval-tests")) {
            return current.getParent();
        }
        return current;
    }
}
