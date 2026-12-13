package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T041, FR-009..FR-013) — the parse-size bands at their boundaries and at both `0`
 * sentinels.
 *
 * <p><b>The defect this exists to prevent.</b> Both size keys are naturally implemented as
 * {@code size >= threshold}, and read that way each `0` sentinel means the OPPOSITE of what the
 * contract says: a disabled cap would refuse every file, and a disabled uncache rule would cache
 * nothing. The settings-object test cannot catch that — it only checks that `0` was parsed as `0` —
 * so the sentinels are exercised here, through the behaviour they control.
 */
class ParseSizeBandTest {

    private static ProjectProfile profile(Map<String, Object> javaParse) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, javaParse), List.of(), Map.of(), "gen-1");
    }

    private static ProjectProfile bands(long uncacheMinBytes, long maxFileBytes) {
        Map<String, Object> block = new HashMap<>();
        block.put("parseUncacheMinBytes", uncacheMinBytes);
        block.put("parseMaxFileBytes", maxFileBytes);
        return profile(block);
    }

    private static Path sourceOfSize(Path dir, String name, int bytes) throws IOException {
        Path file = dir.resolve(name);
        String head = "package p; class " + name.replace(".java", "") + " {}\n//";
        Files.writeString(file, head + "x".repeat(Math.max(0, bytes - head.length())));
        assertThat(Files.size(file)).isEqualTo(bytes);
        return file;
    }

    private static ParseService service(ProjectProfile profile) {
        return ParseService.forRun(ParseRunState.create(), profile, Optional.of(17), 25, "gen-1");
    }

    /**
     * Refusals come out in PATH order even though they happen in descending file size — the order
     * the extractor parses in. This is the same defect the extractor's per-file diagnostic buffering
     * was fixed for in round 5, in the one place that fix could not reach: these are emitted by the
     * parse seam itself, below the extractor's loop.
     *
     * <p>The fixture is built so the two orders DISAGREE, which took a correction to get right: the
     * first draft made {@code A.java} the biggest, so descending size and path order were the same
     * sequence and the assertion would have held with or without the sort. {@code Z.java} is the
     * biggest here and {@code A.java} the smallest, so refusal order is Z, M, A and path order is
     * A, M, Z.
     */
    @Test
    void refusalsAreReportedInPathOrderNotSizeOrder(@TempDir Path dir) throws IOException {
        Path z = sourceOfSize(dir, "Z.java", 900);
        Path m = sourceOfSize(dir, "M.java", 700);
        Path a = sourceOfSize(dir, "A.java", 500);
        ParseService service = service(bands(0, 400));

        // Parse in DESCENDING SIZE, which is what the extractor does and what produced the old order.
        service.parse(z);
        service.parse(m);
        service.parse(a);

        assertThat(refusals(service))
                .as("all three are over the 400-byte cap, or this proves nothing")
                .hasSize(3);
        assertThat(refusals(service)).extracting(Diagnostic::sourceLocation)
                .extracting(location -> location.substring(location.lastIndexOf('/') + 1))
                .as("path order, not the descending-size order they were refused in")
                .containsExactly("A.java", "M.java", "Z.java");
    }

    private static List<Diagnostic> refusals(ParseService service) {
        return service.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.FILE_TOO_LARGE.equals(d.code()))
                .toList();
    }

    // --- the cap boundary ---------------------------------------------------------------------

    @Test
    void oneByteBelowTheCapIsParsed(@TempDir Path dir) throws IOException {
        ParseService service = service(bands(2_000, 4_000));
        ParsedUnit unit = service.parse(sourceOfSize(dir, "Below.java", 3_999));
        assertThat(unit.success()).isTrue();
        assertThat(unit.skippedTooLarge()).isFalse();
        assertThat(refusals(service)).isEmpty();
    }

    @Test
    void exactlyAtTheCapIsRefused(@TempDir Path dir) throws IOException {
        ParseService service = service(bands(2_000, 4_000));
        ParsedUnit unit = service.parse(sourceOfSize(dir, "At.java", 4_000));
        assertThat(unit.skippedTooLarge()).isTrue();
        assertThat(unit.success()).isFalse();
        assertThat(service.backendParseInvocations())
                .as("a refused file is never handed to the parser")
                .isZero();
    }

    @Test
    void theRefusalIsInfoWithPathSizeAndCapAndIsNeverAParseFailure(@TempDir Path dir) throws IOException {
        ParseService service = service(bands(2_000, 4_000));
        Path file = sourceOfSize(dir, "Big.java", 5_000);
        service.parse(file);

        assertThat(refusals(service)).hasSize(1);
        Diagnostic refusal = refusals(service).get(0);
        assertThat(refusal.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(refusal.details()).containsEntry("path", file.toString());
        assertThat(refusal.details()).containsEntry("bytes", 5_000L);
        assertThat(refusal.details()).containsEntry("capBytes", 4_000L);
        assertThat(refusal.recommendedAction())
                .as("actionable per RC-006: it must name the key that changes the outcome")
                .contains("java-parse.parseMaxFileBytes");
        assertThat(service.diagnostics())
                .as("'this indexer declined to read it' and 'this file is not valid Java' are "
                        + "different facts (FR-009): a refusal must not produce a parse-failure code")
                .extracting(Diagnostic::code)
                .noneMatch(code -> code.contains("parse_failure") || code.contains("PARSE_FAILURE"));
    }

    // --- the once-per-run rule (the defect the branch shipped) ---------------------------------

    @Test
    void aRefusedFileIsReportedOnceAndItsMarkerIsNeverEvicted(@TempDir Path dir) throws IOException {
        // Under 347's LRU the refusal marker was evictable, so a cap-1 cache dropped it and the same
        // file was consulted again by every later extractor. Feature 484 (FR-001): a refusal marker
        // counts toward neither the entry cap nor the byte budget, so it stays resident however full
        // the cache is, and the refusal is still reported once (FR-011).
        Map<String, Object> block = new HashMap<>();
        block.put("parseUncacheMinBytes", 2_000);
        block.put("parseMaxFileBytes", 4_000);
        block.put("parseCacheMaxEntries", 1);
        ParseRunState state = ParseRunState.create();
        ParseService service = ParseService.forRun(state, profile(block), Optional.of(17), 25, "gen-1");

        Path big = sourceOfSize(dir, "Big.java", 5_000);
        Path small = dir.resolve("Small.java");
        Files.writeString(small, "package p; class Small {}");

        service.parse(big);
        service.parse(small);   // fills the one admitted slot
        service.parse(big);     // a second extractor reaching the same file
        service.parse(small);
        service.parse(big);     // and a third

        assertThat(refusals(service))
                .as("one refusal per file per run, regardless of how many extractors consult it (FR-011)")
                .hasSize(1);
        assertThat(state.<Map<String, ParsedUnit>>get("java-parse.parse-cache"))
                .as("the marker and the one admitted unit are both resident; the marker is outside the cap")
                .containsOnlyKeys(key(big), key(small));
        assertThat(service.backendParseInvocations())
                .as("only Small was ever handed to the parser, and only once")
                .isEqualTo(1);
    }

    // --- the sentinels ------------------------------------------------------------------------

    @Test
    void aZeroCapNeverRefusesRatherThanRefusingEverything(@TempDir Path dir) throws IOException {
        ParseService service = service(bands(2_000, 0));
        ParsedUnit unit = service.parse(sourceOfSize(dir, "Huge.java", 200_000));
        assertThat(unit.success())
                .as("parseMaxFileBytes=0 means NEVER REFUSE; a literal size >= 0 reading would "
                        + "refuse every file, including empty ones")
                .isTrue();
        assertThat(refusals(service)).isEmpty();
        assertThat(service.backendParseInvocations()).isEqualTo(1);
    }

    @Test
    void aZeroThresholdAttributesCommentsOnEveryFileAndDoesNotAffectAdmission(@TempDir Path dir)
            throws IOException {
        // Feature 484 (FR-008): parseUncacheMinBytes is the comment-attribution threshold only. Its
        // `0` means "attribute comments on every file", and in neither arm does it decide caching.
        Path large = commentedSourceOfSize(dir, "Large.java", 200_000);

        ParseRunState zeroState = ParseRunState.create();
        ParseService zero = ParseService.forRun(zeroState, bands(0, 0), Optional.of(17), 25, "gen-1");
        ParsedUnit commented = zero.parse(large);

        ParseRunState defaultState = ParseRunState.create();
        ParseService byDefault = ParseService.forRun(defaultState, bands(65_536, 0), Optional.of(17), 25,
                "gen-1");
        ParsedUnit commentLess = byDefault.parse(large);

        assertThat(commented.compilationUnit().orElseThrow().getAllComments())
                .as("threshold 0: the javadoc of a 200 KB file is attributed")
                .hasSize(1);
        assertThat(commentLess.compilationUnit().orElseThrow().getAllComments())
                .as("default threshold: the same file is parsed without comment attribution (347 FR-014)")
                .isEmpty();
        assertThat(zero.parse(large)).as("threshold 0: admitted").isSameAs(commented);
        assertThat(byDefault.parse(large))
                .as("default threshold: admitted as well, comment-less (FR-003)")
                .isSameAs(commentLess);
        assertThat(zero.backendParseInvocations() + byDefault.backendParseInvocations()).isEqualTo(2);
        assertThat(zeroState.<Map<?, ?>>get("java-parse.parse-cache")).hasSize(1);
        assertThat(defaultState.<Map<?, ?>>get("java-parse.parse-cache")).hasSize(1);
    }

    @Test
    void aFileAtTheThresholdIsRetainedCommentLessAndServedFromTheCache(@TempDir Path dir) throws IOException {
        ParseRunState state = ParseRunState.create();
        ParseService service = ParseService.forRun(state, bands(4_000, 40_000), Optional.of(17), 25, "gen-1");

        ParsedUnit first = service.parse(commentedSourceOfSize(dir, "Mid.java", 4_000));
        ParsedUnit second = service.parse(dir.resolve("Mid.java"));

        assertThat(first.success()).isTrue();
        assertThat(first.compilationUnit().orElseThrow().getAllComments())
                .as("at the threshold the unit is comment-less (347 FR-014, unchanged)")
                .isEmpty();
        assertThat(second).as("and it is admitted and reused (484 FR-003)").isSameAs(first);
        assertThat(service.backendParseInvocations()).isEqualTo(1);
        assertThat(state.<Map<?, ?>>get("java-parse.parse-cache")).hasSize(1);
    }

    @Test
    void oneByteBelowTheUncacheThresholdIsRetained(@TempDir Path dir) throws IOException {
        ParseRunState state = ParseRunState.create();
        ParseService service = ParseService.forRun(state, bands(4_000, 40_000), Optional.of(17), 25, "gen-1");

        service.parse(sourceOfSize(dir, "Small.java", 3_999));
        assertThat(state.<Map<?, ?>>get("java-parse.parse-cache")).hasSize(1);
    }

    @Test
    void aLargeFileBetweenTwoSmallFilesLeavesBothResident(@TempDir Path dir) throws IOException {
        // Feature 484 (FR-002, TQ-007): 347 FR-013's whole-cache wipe before a large parse is
        // withdrawn. Under the wipe, every large file emptied the cache and the next plugin reparsed
        // everything.
        ParseRunState state = ParseRunState.create();
        ParseService service = ParseService.forRun(state, bands(4_000, 40_000), Optional.of(17), 25, "gen-1");
        Path before = sourceOfSize(dir, "Before.java", 1_000);
        Path after = sourceOfSize(dir, "After.java", 1_200);

        ParsedUnit beforeUnit = service.parse(before);
        service.parse(sourceOfSize(dir, "Mid.java", 8_000));
        ParsedUnit afterUnit = service.parse(after);

        assertThat(state.<Map<String, ParsedUnit>>get("java-parse.parse-cache"))
                .as("nothing was cleared: both small units and the large one are resident")
                .containsOnlyKeys(key(before), key(dir.resolve("Mid.java")), key(after));
        assertThat(service.parse(before)).isSameAs(beforeUnit);
        assertThat(service.parse(after)).isSameAs(afterUnit);
        assertThat(service.backendParseInvocations()).isEqualTo(3);
    }

    private static String key(Path file) {
        return file.toAbsolutePath().normalize() + "@JAVA_17";
    }

    /** A file of exactly {@code bytes} bytes whose only comment is one class javadoc. */
    private static Path commentedSourceOfSize(Path dir, String name, int bytes) throws IOException {
        Path file = dir.resolve(name);
        String type = name.replace(".java", "");
        String head = "package p;\n/** The " + type + " type. */\nclass " + type + " {\n    String s = \"";
        String tail = "\";\n}\n";
        Files.writeString(file, head + "x".repeat(Math.max(0, bytes - head.length() - tail.length())) + tail);
        assertThat(Files.size(file)).isEqualTo(bytes);
        return file;
    }

    // --- feature 379 (US4): the run-level refusal receipt ------------------------------------------

    private static List<Diagnostic> summaries(ParseService service) {
        return service.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.FILE_TOO_LARGE_SUMMARY.equals(d.code()))
                .toList();
    }

    /**
     * T060: the contract is pinned on its own. Field parity across surfaces can agree perfectly on
     * the WRONG code, so the code, severity, producer and cardinality are asserted here and not
     * inferred from the parity test.
     */
    @Test
    void theRefusalSummaryIsOneInfoDiagnosticWithTheCodeAndProducerOfThePerFileReceipt(@TempDir Path dir)
            throws IOException {
        ParseService service = service(bands(2_000, 4_000));
        service.parse(sourceOfSize(dir, "Big.java", 5_000));

        assertThat(JavaParseDiagnosticCodes.FILE_TOO_LARGE_SUMMARY)
                .isEqualTo("java.parse.file-too-large.summary");
        assertThat(summaries(service)).as("exactly one aggregate per run").hasSize(1);
        Diagnostic summary = summaries(service).get(0);
        assertThat(summary.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(summary.producer())
                .as("the same producer the per-file refusal carries")
                .isEqualTo(refusals(service).get(0).producer())
                .isEqualTo(JavaParseDiagnosticCodes.PRODUCER);
        assertThat(summaries(service))
                .as("reading the diagnostics twice does not mint a second aggregate")
                .hasSize(1);
    }

    /** T061, scenario 1: the aggregate reconciles with the per-file receipts of the same run. */
    @Test
    void theSummaryCountsAndSumsExactlyThePerFileRefusals(@TempDir Path dir) throws IOException {
        ParseService service = service(bands(2_000, 4_000));
        service.parse(sourceOfSize(dir, "A.java", 5_000));
        service.parse(sourceOfSize(dir, "B.java", 7_000));
        service.parse(sourceOfSize(dir, "Small.java", 1_000));
        service.parse(dir.resolve("A.java"));

        List<Diagnostic> perFile = refusals(service);
        assertThat(perFile).as("two refused files, the repeat lookup refused once").hasSize(2);
        long perFileBytes = perFile.stream().mapToLong(d -> (Long) d.details().get("bytes")).sum();

        Map<String, Object> details = summaries(service).get(0).details();
        assertThat(details)
                .containsEntry("refusedCount", 2L)
                .containsEntry("refusedBytes", 12_000L)
                .containsEntry("capBytes", 4_000L)
                .containsEntry("capEnabled", true);
        assertThat(details.get("refusedCount")).isEqualTo((long) perFile.size());
        assertThat(details.get("refusedBytes")).isEqualTo(perFileBytes);
        assertThat(details.get("capBytes")).isEqualTo(perFile.get(0).details().get("capBytes"));
    }

    /**
     * T061, scenarios 2 and 3: "the cap cost nothing", "the cap is off" and "nobody measured" are
     * different facts, and the first two are told apart by {@code capEnabled}, without reading
     * {@code capBytes}.
     */
    @Test
    void aZeroRefusalRunStillEmitsTheSummaryAndTheDisabledCapSaysSo(@TempDir Path dir) throws IOException {
        Path file = sourceOfSize(dir, "Small.java", 1_000);

        ParseService capped = service(bands(2_000, 4_000));
        capped.parse(file);
        ParseService disabled = service(bands(2_000, 0));
        disabled.parse(file);

        assertThat(summaries(capped)).as("present with zero refusals").hasSize(1);
        assertThat(summaries(capped).get(0).details())
                .containsEntry("refusedCount", 0L)
                .containsEntry("refusedBytes", 0L)
                .containsEntry("capEnabled", true);
        assertThat(summaries(disabled)).as("present with the cap disabled").hasSize(1);
        assertThat(summaries(disabled).get(0).details())
                .containsEntry("refusedCount", 0L)
                .containsEntry("refusedBytes", 0L)
                .containsEntry("capEnabled", false);
        assertThat(summaries(capped).get(0).details().get("capEnabled"))
                .as("the two zero-refusal runs differ in capEnabled alone")
                .isNotEqualTo(summaries(disabled).get(0).details().get("capEnabled"));
    }

    /** The aggregate is run-level: it sits ahead of the path-ordered per-file refusals. */
    @Test
    void theSummaryPrecedesThePerFileRefusals(@TempDir Path dir) throws IOException {
        ParseService service = service(bands(2_000, 4_000));
        service.parse(sourceOfSize(dir, "Big.java", 5_000));

        List<String> codes = service.diagnostics().stream().map(Diagnostic::code).toList();
        assertThat(codes.indexOf(JavaParseDiagnosticCodes.FILE_TOO_LARGE_SUMMARY))
                .isNotNegative()
                .isLessThan(codes.indexOf(JavaParseDiagnosticCodes.FILE_TOO_LARGE));
    }

    /**
     * Diff gate (Opus): a refusal whose cache marker was EVICTED is still counted once. The repeat
     * lookup in the reconciliation test only hits the cache; this one exercises the
     * {@code refusedPaths} dedupe the aggregate's count actually rests on.
     */
    @Test
    void anEvictedRefusalMarkerIsNotCountedTwice(@TempDir Path dir) throws IOException {
        Map<String, Object> block = new HashMap<>();
        block.put("parseCacheMaxEntries", 1);
        block.put("parseUncacheMinBytes", 2_000L);
        block.put("parseMaxFileBytes", 4_000L);
        ParseService service = service(profile(block));
        Path big = sourceOfSize(dir, "Big.java", 5_000);

        service.parse(big);
        service.parse(sourceOfSize(dir, "S1.java", 500));
        service.parse(sourceOfSize(dir, "S2.java", 600));
        service.parse(big);

        assertThat(refusals(service)).as("one receipt for the one oversized path").hasSize(1);
        assertThat(summaries(service).get(0).details())
                .containsEntry("refusedCount", 1L)
                .containsEntry("refusedBytes", 5_000L);
    }

    /**
     * Diff gate (agy): the aggregate is derived when the list is READ, so a refusal that happens after
     * an earlier read is reflected in the next one, still as a single aggregate.
     */
    @Test
    void aRefusalAfterAnEarlierReadIsReflectedInTheNextReadWithoutASecondAggregate(@TempDir Path dir)
            throws IOException {
        ParseService service = service(bands(2_000, 4_000));
        service.parse(sourceOfSize(dir, "A.java", 5_000));
        assertThat(summaries(service).get(0).details()).containsEntry("refusedCount", 1L);

        service.parse(sourceOfSize(dir, "B.java", 6_000));

        assertThat(summaries(service)).hasSize(1);
        assertThat(summaries(service).get(0).details())
                .containsEntry("refusedCount", 2L)
                .containsEntry("refusedBytes", 11_000L);
    }
}
