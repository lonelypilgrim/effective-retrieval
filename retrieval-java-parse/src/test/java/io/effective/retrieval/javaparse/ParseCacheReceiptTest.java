package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.testing.Sequential;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 484 FR-009a ({@code contracts/parse-cache-receipt.md}): the release receipt. The cache's
 * release action writes one FINE line on the {@code ParseService} logger with the run's counters;
 * it is the only place they are reported, and the identities it carries are what SC-005 checks on
 * the host.
 *
 * <p>{@code @Sequential}: the test changes a JVM-global logger's level and handlers.
 */
@Sequential
class ParseCacheReceiptTest {

    private static final Logger LOG = Logger.getLogger("io.effective.retrieval.javaparse.ParseService");
    private static final Pattern LINE = Pattern.compile("^java-parse parse-cache receipt: (\\w+=\\d+ ?)+$");
    private static final Pattern FIELD = Pattern.compile("(\\w+)=(\\d+)");

    private final List<LogRecord> records = new ArrayList<>();
    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };
    private Level savedLevel;

    @BeforeEach
    void attach() {
        savedLevel = LOG.getLevel();
        capture.setLevel(Level.ALL);
        LOG.addHandler(capture);
    }

    @AfterEach
    void detach() {
        LOG.removeHandler(capture);
        LOG.setLevel(savedLevel);
    }

    private static ProjectProfile profile(Map<String, Object> block) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, block), List.of(), Map.of(), "gen-1");
    }

    private static ParseService service(ParseRunState state, Map<String, Object> block) {
        return ParseService.forRun(state, profile(block), Optional.of(17), 25, "gen-1", 1L << 32);
    }

    /** Releases the run state with FINE on, and returns the parsed receipt fields in order. */
    private Map<String, Long> releaseAndReadReceipt(ParseRunState state) {
        LOG.setLevel(Level.FINE);
        state.releaseTransient();
        List<String> lines = records.stream().map(LogRecord::getMessage)
                .filter(m -> m.startsWith("java-parse parse-cache receipt:")).toList();
        assertThat(lines).as("exactly one receipt per released cache").hasSize(1);
        assertThat(records.get(records.size() - 1).getLevel()).isEqualTo(Level.FINE);
        String line = lines.get(0);
        assertThat(line).matches(LINE);
        Map<String, Long> fields = new LinkedHashMap<>();
        Matcher m = FIELD.matcher(line);
        while (m.find()) {
            fields.put(m.group(1), Long.parseLong(m.group(2)));
        }
        assertThat(fields.keySet()).as("contract field order").containsExactly("requests", "hits",
                "backendParses", "refusalAnswers", "admittedUnits", "admittedSourceBytes", "notAdmitted",
                "failures", "budgetSourceBytes", "entryCap", "occupiedHeapBytes", "pressureReleases",
                "releasedUnits");
        assertReconciles(fields);
        return fields;
    }

    /** The four identities of the receipt contract. */
    private static void assertReconciles(Map<String, Long> f) {
        assertThat(f.get("hits") + f.get("backendParses") + f.get("refusalAnswers"))
                .as("hits + backendParses + refusalAnswers == requests").isEqualTo(f.get("requests"));
        assertThat(f.get("admittedSourceBytes")).isLessThanOrEqualTo(f.get("budgetSourceBytes"));
        assertThat(f.get("entryCap") == 0 || f.get("admittedUnits") <= f.get("entryCap")).isTrue();
        assertThat(f.get("failures") + f.get("notAdmitted"))
                .as("failures + notAdmitted <= backendParses").isLessThanOrEqualTo(f.get("backendParses"));
        assertThat(f.get("pressureReleases")).isBetween(0L, 1L);
        assertThat(f.get("releasedUnits")).isLessThanOrEqualTo(f.get("admittedUnits"));
        assertThat(f.get("pressureReleases") == 1 || f.get("releasedUnits") == 0).isTrue();
    }

    @Test
    void aLatePluginRequestAfterTheJavaSourceDrainIsCountedAsAHit(@TempDir Path dir) throws IOException {
        // java-source builds the first service, parses, and drains diagnostics; a later extractor
        // builds its own service over the same run state. The counters live on the shared slot, so
        // the late request is a hit on the same cache, not a fresh service's first miss.
        Path file = dir.resolve("A.java");
        Files.writeString(file, "package p; class A {}");
        ParseRunState state = ParseRunState.create();
        ParseService javaSource = service(state, Map.of());
        ParsedUnit first = javaSource.parse(file);
        javaSource.diagnostics();

        ParseService latePlugin = service(state, Map.of());
        assertThat(latePlugin.parse(file)).isSameAs(first);

        Map<String, Long> f = releaseAndReadReceipt(state);
        assertThat(f).containsEntry("requests", 2L).containsEntry("hits", 1L)
                .containsEntry("backendParses", 1L).containsEntry("admittedUnits", 1L);
    }

    @Test
    void aMixedRunReconcilesAndNeverCountsAFailureAsNotAdmitted(@TempDir Path dir) throws IOException {
        // Entry cap 2. A and B are admitted, C is a success that does not fit (notAdmitted), F1 and
        // F2 fail (failures, never notAdmitted), A and B are then hits, and the oversized H is refused
        // twice (one new marker, one existing).
        Path a = write(dir, "A", "package p; class A {}");
        Path b = write(dir, "B", "package p; class B {}");
        Path c = write(dir, "C", "package p; class C {}");
        Path f1 = write(dir, "F1", "package p; class F1 { void m( }");
        Path f2 = write(dir, "F2", "package p; class F2 { void m( }");
        Path h = write(dir, "H", "package p; class H {}\n//" + "x".repeat((int) ParseService.PARSE_SKIP_MIN_BYTES));
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, Map.of("parseCacheMaxEntries", 2, "parseCacheHeapShare", 0.5));
        for (Path p : List.of(a, b, c, f1, f2, a, b, h, h)) {
            svc.parse(p);
        }

        Map<String, Long> f = releaseAndReadReceipt(state);
        long budget = (1L << 32) / 2 / ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode());
        assertThat(f).containsExactlyEntriesOf(ordered(
                "requests", 9, "hits", 2, "backendParses", 5, "refusalAnswers", 2, "admittedUnits", 2,
                "admittedSourceBytes", Files.size(a) + Files.size(b), "notAdmitted", 1, "failures", 2,
                "budgetSourceBytes", budget, "entryCap", 2, "occupiedHeapBytes", 0, "pressureReleases", 0,
                "releasedUnits", 0));
    }

    @Test
    void anIOExceptionFromFilesSizeMovesNoCounter(@TempDir Path dir) {
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, Map.of());

        assertThatThrownBy(() -> svc.parse(dir.resolve("Missing.java")))
                .isInstanceOf(NoSuchFileException.class);

        Map<String, Long> f = releaseAndReadReceipt(state);
        assertThat(f).containsEntry("requests", 0L).containsEntry("backendParses", 0L)
                .containsEntry("failures", 0L);
    }

    @Test
    void aBackendThatThrowsAfterTheSizeReadCountsARequestAndABackendParseOnly(@TempDir Path dir)
            throws IOException {
        // contracts/parse-cache-receipt.md: "one that throws from the backend parse is counted in
        // requests and backendParses only". A file without read permission still has a size (metadata),
        // so the size read succeeds and the backend's read throws.
        Path unreadable = write(dir, "D", "package p; class D {}");
        assumeTrue(unreadable.toFile().setReadable(false, false) && !Files.isReadable(unreadable),
                "the file system must honour a cleared read bit (not running as root)");
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, Map.of());

        try {
            assertThatThrownBy(() -> svc.parse(unreadable)).isInstanceOf(IOException.class);
        } finally {
            unreadable.toFile().setReadable(true, false);
        }

        Map<String, Long> f = releaseAndReadReceipt(state);
        assertThat(f).containsEntry("requests", 1L).containsEntry("backendParses", 1L)
                .containsEntry("hits", 0L).containsEntry("refusalAnswers", 0L)
                .containsEntry("failures", 0L).containsEntry("notAdmitted", 0L)
                .containsEntry("admittedUnits", 0L);
    }

    @Test
    void aRefusalAfterTheReleaseRecordsNoMarkerAndStillReconciles(@TempDir Path dir) throws IOException {
        Path huge = write(dir, "H", "package p; class H {}\n//" + "x".repeat((int) ParseService.PARSE_SKIP_MIN_BYTES));
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, Map.of());
        AdmissionParsedUnitCache cache = state.get("java-parse.parse-cache");
        releaseAndReadReceipt(state);

        assertThat(svc.parse(huge).skippedTooLarge()).isTrue();

        assertThat(cache).as("no marker is pinned past the release").isEmpty();
        assertThat(cache.requests()).isEqualTo(cache.hits() + cache.backendParses() + cache.refusalAnswers());
        assertThat(cache.refusalAnswers()).isEqualTo(1);
    }

    @Test
    void anEmptyRunEmitsAReconcilingZeroReceipt() {
        ParseRunState state = ParseRunState.create();
        service(state, Map.of("parseCacheMaxEntries", 0, "parseCacheHeapShare", 0.5));

        Map<String, Long> f = releaseAndReadReceipt(state);
        long budget = (1L << 32) / 2 / ParseService.retainedBytesPerSourceByte(AstCompaction.forProcess().mode());
        assertThat(f).containsExactlyEntriesOf(ordered(
                "requests", 0, "hits", 0, "backendParses", 0, "refusalAnswers", 0, "admittedUnits", 0,
                "admittedSourceBytes", 0, "notAdmitted", 0, "failures", 0, "budgetSourceBytes", budget,
                "entryCap", 0, "occupiedHeapBytes", 0, "pressureReleases", 0, "releasedUnits", 0));
    }

    @Test
    void theReleaseEmptiesTheMapALiveServiceHoldsAndItStaysEmpty(@TempDir Path dir) throws IOException {
        // 347 FR-016: a live service aliases the cache map. A supplied release action replaces core's
        // generic clear, so the action itself must empty the map, and a parse after the release must
        // not repopulate it (the units would then be pinned past the run).
        Path file = write(dir, "A", "package p; class A {}");
        ParseRunState state = ParseRunState.create();
        ParseService svc = service(state, Map.of());
        svc.parse(file);
        AdmissionParsedUnitCache cache = state.get("java-parse.parse-cache");
        assertThat(cache).hasSize(1);

        releaseAndReadReceipt(state);
        assertThat(cache).isEmpty();
        assertThat(cache.released()).isTrue();

        assertThat(svc.parse(file).success()).isTrue();
        assertThat(cache).as("a post-release parse is served but never retained").isEmpty();
        state.releaseTransient();
        assertThat(records).as("a second release writes no second receipt").hasSize(1);
    }

    @Test
    void nothingIsWrittenToStdout(@TempDir Path dir) throws IOException {
        // The MCP server's stdout is its JSON-RPC stream. The receipt must reach only the logger.
        Path file = write(dir, "A", "package p; class A {}");
        ParseRunState state = ParseRunState.create();
        service(state, Map.of()).parse(file);
        PrintStream saved = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            releaseAndReadReceipt(state);
        } finally {
            System.setOut(saved);
        }
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void theReceiptIsSilentAtTheDefaultLevel(@TempDir Path dir) throws IOException {
        // No level change: under the JDK default configuration (root at INFO) FINE is not loggable,
        // so a default run's stderr is unchanged by this feature.
        Path file = write(dir, "A", "package p; class A {}");
        ParseRunState state = ParseRunState.create();
        service(state, Map.of()).parse(file);

        assertThat(LOG.isLoggable(Level.FINE)).isFalse();
        state.releaseTransient();
        assertThat(records).isEmpty();
    }

    private static Path write(Path dir, String type, String content) throws IOException {
        Path file = dir.resolve(type + ".java");
        Files.writeString(file, content, StandardCharsets.US_ASCII);
        return file;
    }

    private static Map<String, Long> ordered(Object... pairs) {
        Map<String, Long> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], ((Number) pairs[i + 1]).longValue());
        }
        return map;
    }
}
