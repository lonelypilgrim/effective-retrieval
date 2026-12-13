package io.effective.retrieval.size;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 358 (ROADMAP #222, FR-007..FR-009) — the recurrence guard for async index work left
 * running against a {@code @TempDir}.
 *
 * <p>Feature 357's lesson, applied: a guard that enumerates the classes this feature fixed would go
 * green for the next instance. The predicate keys on the <b>shape</b>, and every verdict it can
 * return is exercised below against a materialized fixture tree — including the two "must fire"
 * shapes, which is why those fixtures live as {@code .java.txt} testdata off the production scan
 * roots and are written out as real {@code .java} only inside a temp directory. Left as live test
 * sources they would fail {@code clean verify} forever; left as {@code .java.txt} on the scan path
 * they would never meet the {@code *.java} filter and every verdict would be vacuous.
 */
class AsyncIndexTempDirReleaseGuardTest {

    private static final String ROOT_PROPERTY = "er.reactor.root";

    /**
     * FR-008. The at-risk population the guard actually evaluates, across BOTH routes into async
     * indexing: the facade ({@code withRuntimeFactory} + {@code indexProject}) and the gateway
     * ({@code gatewayForTier}/{@code gatewayWithRuntimeFactory} + {@code action=reindex}), in either
     * case with a {@code @TempDir}. Files using only the synchronous
     * {@code new McpRetrievalFacade(service)} constructor cannot race and are not counted — see
     * {@code specs/358-async-index-tempdir-race/audit.md}.
     *
     * <p>Pinned at the measured population (31 files across `retrieval-tests`, `retrieval-mcp` and
     * `retrieval-cli` — a fourth review measured 31 where this said 30, leaving the floor one below
     * the population so a file could vanish unnoticed), not at some smaller safe-looking number: FR-008 requires the floor to be at
     * least the population the guard covers, so that a single at-risk file vanishing from the scan
     * fails instead of passing quietly. An earlier value of 14 was below the population and the diff
     * gate caught it.
     *
     * <p>A floor rather than an exact pin, and deliberately not 1: a floor of 1 permits exactly the
     * silent narrow scan this is here to prevent. If it fails because tests were legitimately
     * removed, lower it and say so — that is the same discipline the hot-class pins carry.
     */
    private static final int MINIMUM_AT_RISK_FILES_EXAMINED = 31;

    /** Sanity floor on the walk itself, independent of how many files match the at-risk shape. */
    private static final int MINIMUM_FILES_WALKED = 400;

    @Test
    void noTestLeavesAsyncIndexWorkRunningAgainstATempDir() {
        AsyncIndexTempDirReleaseGuard.Result result =
                AsyncIndexTempDirReleaseGuard.scan(testSourceRoots(reactorRoot()));

        assertThat(result.filesWalked())
                .describedAs("test files walked. A guard that walks nothing passes everything.")
                .isGreaterThanOrEqualTo(MINIMUM_FILES_WALKED);

        // SC-005: the live coverage claim, through the SAME check the floor test exercises below.
        // Asserting the count inline here would leave the floor enforced in only one place, and
        // deleting it would then break nothing -- which is what the diff gate found.
        assertFloor(result);

        assertThat(result.offenders())
                .describedAs("tests that submit async index work against a @TempDir and return "
                        + "without releasing it. The job keeps writing <root>/.effective-retrieval "
                        + "while JUnit deletes the directory, and it surfaces as 'Failed to close "
                        + "extension context' against an unrelated class. Release with "
                        + "AsyncIndexReleaseFixture.awaitTerminal(facade, root). See feature 358.")
                .isEmpty();
    }

    @Test
    void thePredicateReturnsEveryVerdictItClaimsTo(@TempDir Path fixtureTree) {
        // Materialized as real .java so the SAME *.java filter the live scan uses applies here.
        List<String> fixtures = List.of("CorpusPathFixture", "RunningThenReleaseFixture",
                "ExemptedFixture", "WrongRootReleaseFixture", "UnawaitedFixture",
                "SiblingReleaseFixture", "GatewayFreshAssertionFixture", "GatewayPollingFixture",
                "ModifiedTempDirFixture",
                // Six added after a fresh review demonstrated each of these slipping through.
                "GatewayLoopDecoyFixture", "DeclaredNeverCalledFixture", "ThreeArgGatewayFixture",
                "CrossRouteExemptionFixture", "SecondSubmitFixture", "ReleaseBeforeSubmitFixture",
                // Eight more, each pinning an attack a second fresh review ran successfully.
                "AfterEachOnlyFixture", "AfterEachOffByOneFixture", "AdjacentExemptionFixture",
                "HelperWrongRootFixture", "ReceiverLaunderFixture", "LoopAssertionDecoyFixture",
                "FluentBindingFixture", "OneLineAnnotationFixture",
                // Three more from a fourth review.
                "CrossHelperExemptionFixture", "ResolveSubRootFixture", "ThisQualifiedCallerFixture",
                // Two from a fifth review.
                "InlineThenHelperExemptionFixture", "FieldAliasFixture",
                // From a sixth review: a synchronous call must not block a marker.
                "SyncCallBetweenMarkerFixture",
                // From the final review: a glob literal must not blank the release after it.
                "GlobLiteralFixture");
        fixtures.forEach(name -> materialize(name, fixtureTree));

        AsyncIndexTempDirReleaseGuard.Result result =
                AsyncIndexTempDirReleaseGuard.scan(List.of(fixtureTree));

        assertThat(result.examined())
                .describedAs("every fixture must match the at-risk shape, or the verdicts below "
                        + "are vacuous — a fixture the scan skips 'passes' for the wrong reason")
                .isEqualTo(30);

        List<String> firedOn = result.offenders().stream()
                .map(o -> o.file().replace(".java", "") + "#" + o.method()).sorted().toList();

        assertThat(firedOn).containsExactlyInAnyOrder(
                // a marker on a facade site must not absolve a gateway site elsewhere
                "CrossRouteExemptionFixture#aRealReindexReportsRunning",
                // a helper declared and never called releases nothing
                "DeclaredNeverCalledFixture#reindexReportsRunning",
                // asserting FRESH is not waiting for it
                "GatewayFreshAssertionFixture#assertsFreshnessWithoutEverWaitingForIt",
                // ...and neither is an ordinary loop that happens to sit nearby
                "GatewayLoopDecoyFixture#anOrdinaryLoopIsNotAPoll",
                // a modifier on the @TempDir field must not hide the declaration
                "ModifiedTempDirFixture#indexesAndReturnsWithoutReleasing",
                // a release written before the submit waits for nothing
                "ReleaseBeforeSubmitFixture#releasesBeforeItSubmits",
                // one release does not launder a second submit later in the same method
                "SecondSubmitFixture#releasesTheFirstSubmitButNotTheSecond",
                // the sibling's release does NOT launder this method
                "SiblingReleaseFixture#thisOneDoesNot",
                // the three-arg gateway over a facade bound on an earlier line
                "ThreeArgGatewayFixture#reindexesThroughAThreeArgGateway",
                // a marker for one helper must not absolve a different helper's call
                "CrossHelperExemptionFixture#reindexReal",
                // a marker for an inline submit must not absolve a helper below it
                "InlineThenHelperExemptionFixture#submitReal",
                // resolve() makes a DIFFERENT directory, not an alias
                "ResolveSubRootFixture#awaitsANestedDirectoryInsteadOfTheIndexedRoot",
                // @AfterEach flag landed on the FOLLOWING method: laundered the whole file
                "AfterEachOffByOneFixture#thisOneForgets",
                // a marker binds to the next site only
                "AdjacentExemptionFixture#aMarkedRefusalMustNotCoverTheRealSubmitBelowIt",
                // helper indirection kept the target-path and same-flow rules
                "HelperWrongRootFixture#indexIt",
                // a release naming a non-@TempDir root is still another root
                "ReceiverLaunderFixture#releasesTheReceiverOnANonTempDirRoot",
                // reading status in a loop is not waiting for it
                "LoopAssertionDecoyFixture#assertsInsideALoopWithoutEverWaiting",
                // a line-wrapped binding must still be examined
                "FluentBindingFixture#bindsTheFacadeAcrossTwoLines",
                // an annotation on the signature line must not hide the method
                "OneLineAnnotationFixture#indexesOnOneLineAnnotation",
                "UnawaitedFixture#indexesAndReturnsWithoutReleasing",
                // a release applied to a different root is not a release
                "WrongRootReleaseFixture#releasesTheWrongRoot");

        // Stated as its own assertion because "did not appear in the list" is easy to satisfy by
        // accident — e.g. by failing to parse the file at all.
        assertThat(firedOn)
                .describedAs("target-path rule, FR-003a, and the reason-bearing exemption")
                .doesNotContain("GatewayPollingFixture#<class>",
                        "CorpusPathFixture#indexesAFixedCorpusNotTheTempDir",
                        "RunningThenReleaseFixture#observesRunningThenReleases",
                        "ExemptedFixture#indexesARootThatIsRefusedBeforeAnyJobIsSubmitted",
                        "SiblingReleaseFixture#thisOneReleases",
                        // the advertised @AfterEach release shape must actually work
                        "AfterEachOnlyFixture#indexesAndIsReleasedInTeardown",
                        "AfterEachOffByOneFixture#thisOneReleasesProperly",
                        // a this.-qualified caller is still a caller
                        "ThisQualifiedCallerFixture#indexIt",
                        // an alias hoisted to a field is still an alias
                        "FieldAliasFixture#releasesThroughTheHoistedAlias",
                        // a synchronous indexProject between marker and site is not a site
                        "SyncCallBetweenMarkerFixture#submitRefused",
                        // a "/*"-bearing literal must not erase the rest of the method
                        "GlobLiteralFixture#aGlobLiteralMustNotBlankTheRelease");
    }

    @Test
    void aNarrowedScanFailsTheFloorEvenThoughItFindsNoOffenders(@TempDir Path narrowTree) {
        // FR-008 / TQ-001c. The tree deliberately contains ONLY predicate-passing files: if it held a
        // must-fire shape, a guard with no floor at all could "fail the scan" for predicate reasons
        // and this test would pass while proving nothing about the floor.
        materialize("RunningThenReleaseFixture", narrowTree);
        materialize("CorpusPathFixture", narrowTree);

        AsyncIndexTempDirReleaseGuard.Result result =
                AsyncIndexTempDirReleaseGuard.scan(List.of(narrowTree));

        assertThat(result.offenders())
                .describedAs("precondition: this tree must be clean, so the only thing left to fail "
                        + "is the floor")
                .isEmpty();
        assertThat(result.examined())
                .describedAs("precondition: a narrowed scan, 0 < n < the floor")
                .isPositive()
                .isLessThan(MINIMUM_AT_RISK_FILES_EXAMINED);

        // TQ-001c: the floor must actually FAIL here. Asserting only that the count is small would
        // stay green even if the floor check were deleted outright, which is precisely the hole this
        // test exists to close.
        assertThatThrownBy(() -> assertFloor(result))
                .isInstanceOf(AssertionError.class)
                // Matches a phrase the floor diagnostic actually contains. Asserting on prose is a
                // coupling, so keep it to a short stable phrase -- a wording change broke this once.
                .hasMessageContaining("at-risk shape");
    }

    /** The single floor check. Shared so the live scan and the narrow-tree case cannot diverge. */
    private static void assertFloor(AsyncIndexTempDirReleaseGuard.Result result) {
        assertThat(result.examined())
                .describedAs("files MATCHING the at-risk shape that the guard inspected. Note this "
                        + "counts files, not scored submit sites: 7 of the 31 contain no site the "
                        + "predicate can score (an aliased Path, a var-bound facade), so this floor is "
                        + "a weaker guarantee than '31 files fully checked'. If this drops, the scan "
                        + "narrowed or the shape matcher broke; either way 'no offenders' would stop "
                        + "meaning 'looked and found none'. If tests were legitimately removed, lower "
                        + "this floor in the same commit AND say why — that is the discipline the "
                        + "hot-class pins carry, and an unexplained drop is indistinguishable from a "
                        + "broken scan.")
                .isGreaterThanOrEqualTo(MINIMUM_AT_RISK_FILES_EXAMINED);
    }

    private static void materialize(String name, Path into) {
        try (var in = AsyncIndexTempDirReleaseGuardTest.class.getResourceAsStream(
                "/async-index-guard-fixtures/" + name + ".java.txt")) {
            if (in == null) {
                throw new IllegalStateException("missing guard fixture: " + name);
            }
            Files.write(into.resolve(name + ".java"), in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException("materializing " + name, e);
        }
    }

    /**
     * One level below the reactor root only. Nested sample projects (for example
     * a sample project's own {@code src/test/java}) are NOT walked; no at-risk file lives there today, and this is
     * stated so the coverage is not mistaken for whole-tree.
     */
    private static List<Path> testSourceRoots(Path reactorRoot) {
        List<Path> roots = new ArrayList<>();
        try (Stream<Path> modules = Files.list(reactorRoot)) {
            modules.filter(Files::isDirectory)
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted()
                    .map(p -> p.resolve("src/test/java"))
                    .filter(Files::isDirectory)
                    .forEach(roots::add);
        } catch (IOException e) {
            throw new UncheckedIOException("listing modules under " + reactorRoot, e);
        }
        return roots;
    }

    private static Path reactorRoot() {
        String configured = System.getProperty(ROOT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(Markers.CANNOT_MEASURE
                    + " reactor root unknown: system property '" + ROOT_PROPERTY + "' is unset.");
        }
        return Path.of(configured).normalize();
    }
}
