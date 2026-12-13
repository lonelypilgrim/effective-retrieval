package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-004, FR-010, FR-011b, FR-011c, FR-022a): the recorder's own contract.
 *
 * <p>The properties under test are the ones that make the instrument trustworthy rather than merely
 * present: a header exists before any call, sequence numbers have no gaps, durations come from the
 * injected clock exactly, and every failure path degrades to not-tracing without touching the
 * caller.
 */
class CallTraceRecorderTest {

    private static final Path UNUSED = null;

    private record Harness(CallTraceRecorder recorder, ByteArrayOutputStream err, Path directory) {
        String stderr() {
            return err.toString(StandardCharsets.UTF_8);
        }

        List<String> lines() throws Exception {
            try (var stream = Files.list(directory)) {
                Path file = stream.filter(p -> p.toString().endsWith(".jsonl")).findFirst().orElse(null);
                return file == null ? List.of() : Files.readAllLines(file, StandardCharsets.UTF_8);
            }
        }
    }

    private static Harness open(Path directory, TraceServerFixture.SteppingClock clock, String generation) {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        CallTraceRecorder recorder = CallTraceRecorder.open(
                new CallTraceConfig(directory, CallTraceConfig.ENABLED_BY_ENV), clock, err, generation);
        return new Harness(recorder, errBytes, directory);
    }

    private static void record(CallTraceRecorder recorder, String tool, long durationMs, String generation) {
        recorder.record(tool, TraceEntry.OUTCOME_OK, null, ArgumentShape.empty(),
                "0".repeat(32), null, durationMs, 10L, false, generation);
    }

    // ------------------------------------------------------- FR-011b: the header

    @Test
    void anEnabledSessionWithZeroCallsStillWritesAHeaderOnlyRecord(@TempDir Path dir) throws Exception {
        Harness harness = open(dir, new TraceServerFixture.SteppingClock(1_000L, 1L), "gen-1");

        assertThat(harness.recorder().enabled()).isTrue();
        List<String> lines = harness.lines();
        assertThat(lines).as("a missing file and an empty file are both wrong").hasSize(1);
        JsonNode header = ResponseJson.mapper().readTree(lines.get(0));
        // FR-019: a RELATION, not a literal. The version a producer writes must be the producer's
        // own constant AND a member of the reader's declared supported set. Re-pinning this to a
        // new literal after a bump is the same defect at a new value -- feature 378 measured 74
        // such sites propagating from ONE bump, and feature 380's fold wrote a fresh pin one line
        // below the one it was fixing.
        assertThat(header.path("schemaVersion").asInt()).isEqualTo(TraceHeader.SCHEMA_VERSION);
        assertThat(TraceSummariser.SUPPORTED_SCHEMA_VERSIONS).contains(TraceHeader.SCHEMA_VERSION);
        assertThat(header.path("captureLevel").asText()).isEqualTo("shape-only");
        assertThat(header.path("generationIdAtStart").asText()).isEqualTo("gen-1");
        assertThat(header.path("startedAtEpochMs").asLong()).isEqualTo(1_000L);
    }

    @Test
    void theSessionIdIsOpaqueAndIsAlsoTheFilename(@TempDir Path dir) throws Exception {
        Harness harness = open(dir, new TraceServerFixture.SteppingClock(1_000L, 1L), null);

        String sessionId = harness.recorder().sessionId();
        assertThat(sessionId).matches("[0-9a-f]{32}");
        assertThat(sessionId)
                .as("derived from nothing: no path or host text may leak through the id (FR-015)")
                .doesNotContain(dir.getFileName().toString());
        try (var stream = Files.list(dir)) {
            assertThat(stream.map(p -> p.getFileName().toString()))
                    .containsExactly(sessionId + ".jsonl");
        }
    }

    // ------------------------------------------------------- sequence and duration

    @Test
    void sequenceNumbersStartAtOneAndHaveNoGaps(@TempDir Path dir) throws Exception {
        Harness harness = open(dir, new TraceServerFixture.SteppingClock(1_000L, 1L), "gen-1");

        for (int i = 0; i < 5; i++) {
            record(harness.recorder(), "get_tool_docs", 3L, "gen-1");
        }

        List<String> lines = harness.lines();
        assertThat(lines).hasSize(6);
        for (int i = 1; i < lines.size(); i++) {
            assertThat(ResponseJson.mapper().readTree(lines.get(i)).path("seq").asInt()).isEqualTo(i);
        }
    }

    @Test
    void theRecordedDurationIsExactlyWhatTheCallerMeasured(@TempDir Path dir) throws Exception {
        // TQ-006: with an injected clock the duration is an exact value, not a tolerance. A weakly
        // asserted duration is how a hook that never reads the start timestamp passes.
        Harness harness = open(dir, new TraceServerFixture.SteppingClock(1_000L, 1L), "gen-1");

        record(harness.recorder(), "get_tool_docs", 42L, "gen-1");

        JsonNode entry = ResponseJson.mapper().readTree(harness.lines().get(1));
        assertThat(entry.path("durationMs").asLong()).isEqualTo(42L);
    }

    @Test
    void eachEntryIsExactlyOneLineSoATruncatedTailCostsOnlyTheLastEntry(@TempDir Path dir) throws Exception {
        Harness harness = open(dir, new TraceServerFixture.SteppingClock(1_000L, 1L), "gen-1");
        record(harness.recorder(), "get_tool_docs", 1L, "gen-1");
        record(harness.recorder(), "search_source", 2L, "gen-1");

        Path file;
        try (var stream = Files.list(dir)) {
            file = stream.filter(p -> p.toString().endsWith(".jsonl")).findFirst().orElseThrow();
        }
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        // Simulate an abrupt kill: cut the final line in half.
        Files.writeString(file, raw.substring(0, raw.length() - 20), StandardCharsets.UTF_8);

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertThat(ResponseJson.mapper().readTree(lines.get(0)).path("schemaVersion").asInt())
                .isEqualTo(TraceHeader.SCHEMA_VERSION);
        assertThat(ResponseJson.mapper().readTree(lines.get(1)).path("seq").asInt()).isEqualTo(1);
    }

    // ------------------------------------------------------- FR-011c: fail closed

    @Test
    void anUnwritableDestinationAtStartYieldsOneDiagnosticAndNoFile(@TempDir Path dir) throws Exception {
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "not a directory", StandardCharsets.UTF_8);
        // Asking for a directory UNDER a regular file cannot succeed on any platform.
        Harness harness = open(blocked.resolve("traces"), new TraceServerFixture.SteppingClock(1L, 1L), null);

        assertThat(harness.recorder().enabled())
                .as("FR-011c takes precedence over FR-011b: no header when the destination is unusable")
                .isFalse();
        assertThat(harness.stderr()).contains(TraceDiagnosticCodes.DEST_UNWRITABLE);
        assertThat(Files.exists(blocked.resolve("traces"))).isFalse();
    }

    @Test
    void aFailedClosedRecorderSilentlyIgnoresEveryRecordCall(@TempDir Path dir) {
        Path blocked = dir.resolve("blocked");
        try {
            Files.writeString(blocked, "x", StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        Harness harness = open(blocked.resolve("traces"), new TraceServerFixture.SteppingClock(1L, 1L), null);

        // The point of the test: this must not throw, and must not fail the caller.
        record(harness.recorder(), "get_tool_docs", 1L, null);

        assertThat(harness.recorder().enabled()).isFalse();
    }

    @Test
    void theStartDiagnosticIsEmittedExactlyOnce(@TempDir Path dir) throws Exception {
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "x", StandardCharsets.UTF_8);
        Harness harness = open(blocked.resolve("traces"), new TraceServerFixture.SteppingClock(1L, 1L), null);

        record(harness.recorder(), "get_tool_docs", 1L, null);
        record(harness.recorder(), "get_tool_docs", 1L, null);

        long occurrences = harness.stderr().lines()
                .filter(line -> line.contains(TraceDiagnosticCodes.DEST_UNWRITABLE))
                .count();
        assertThat(occurrences).isEqualTo(1);
    }

    // ------------------------------------------------------- the disabled recorder

    @Test
    void theDisabledRecorderIsInertAndReadsNoClock() {
        CallTraceRecorder recorder = CallTraceRecorder.disabled();

        assertThat(recorder.enabled()).isFalse();
        assertThat(recorder.now()).isZero();
        assertThat(recorder.sessionId()).isNull();
        record(recorder, "get_tool_docs", 1L, null);
    }

    @Test
    void openingWithADisabledConfigReturnsTheInertRecorder() {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        CallTraceRecorder recorder = CallTraceRecorder.open(CallTraceConfig.disabled(),
                new TraceServerFixture.SteppingClock(1L, 1L),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8), null);

        assertThat(recorder.enabled()).isFalse();
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void concurrentRecordsNeverSpliceTwoObjectsOntoOneLine(@TempDir Path dir) throws Exception {
        Harness harness = open(dir, new TraceServerFixture.SteppingClock(1_000L, 1L), "gen-1");
        int writers = 8;
        int perWriter = 25;

        List<Thread> threads = java.util.stream.IntStream.range(0, writers)
                .mapToObj(w -> Thread.ofVirtual().unstarted(() -> {
                    for (int i = 0; i < perWriter; i++) {
                        record(harness.recorder(), "get_tool_docs", 1L, "gen-1");
                    }
                }))
                .toList();
        threads.forEach(Thread::start);
        for (Thread thread : threads) {
            thread.join();
        }

        List<String> lines = harness.lines();
        assertThat(lines).hasSize(writers * perWriter + 1);
        for (String line : lines) {
            // Every line parses on its own: a spliced write would break in the MIDDLE of the file,
            // where FR-004's "at most the final entry" promise cannot help a reader.
            assertThat(ResponseJson.mapper().readTree(line).isObject()).isTrue();
        }
    }

    @Test
    void recordedFieldsSurviveTheRoundTripThroughDisk(@TempDir Path dir) throws Exception {
        Harness harness = open(dir, new TraceServerFixture.SteppingClock(1_000L, 1L), "gen-1");

        harness.recorder().record("search_source", TraceEntry.OUTCOME_TOOL_ERROR, "boom",
                new ArgumentShape(Map.of("query", "string"), 3, 1, true),
                "a".repeat(32), Map.of("query", new PredicateSet(true, false, false, false)),
                11L, 2048L, true, "gen-2");

        JsonNode entry = ResponseJson.mapper().readTree(harness.lines().get(1));
        assertThat(entry.path("tool").asText()).isEqualTo("search_source");
        assertThat(entry.path("outcome").asText()).isEqualTo("tool_error");
        assertThat(entry.path("errorCode").asText()).isEqualTo("boom");
        assertThat(entry.path("shape").path("nestedKeysElided").asInt()).isEqualTo(3);
        assertThat(entry.path("shape").path("unknownTopLevelKeys").asInt()).isEqualTo(1);
        assertThat(entry.path("shape").path("truncated").asBoolean()).isTrue();
        assertThat(entry.path("resultBytes").asLong()).isEqualTo(2048L);
        assertThat(entry.path("deferred").asBoolean()).isTrue();
        assertThat(entry.path("generationId").asText()).isEqualTo("gen-2");
    }
}
