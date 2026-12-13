package io.effective.retrieval.mcp.trace;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T011 and T010a — {@link CallTraceRecorder#recordCensus} on disk.
 *
 * <p>Covers: at most one line per recorder; the once-token consumed on the CALL rather than on a
 * successful write; an unwritable destination leaving the record valid and censusless; and
 * {@code afterSeq} in BOTH its cases — a field whose only tested value is a constant is a field with
 * an untested branch.
 */
class CallTraceRecorderCensusTest {

    @TempDir
    Path directory;

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private CallTraceRecorder open(Path destination) {
        return CallTraceRecorder.open(new CallTraceConfig(destination, "env"),
                new AtomicLong(1_725_400_000_000L)::incrementAndGet,
                new PrintStream(err, true, StandardCharsets.UTF_8), null);
    }

    private List<String> record(Path destination) throws Exception {
        try (var files = Files.list(destination)) {
            Path file = files.filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                    .findFirst().orElseThrow();
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        }
    }

    private static void call(CallTraceRecorder recorder, String tool) {
        recorder.record(tool, TraceEntry.OUTCOME_OK, null,
                ArgumentShape.empty(), "d", null, 1L, 2L, false, null);
    }

    // --- one line, and it is the census --------------------------------------------------------

    @Test
    void aCensusIsAppendedAsOneLineAfterTheHeader() throws Exception {
        CallTraceRecorder recorder = open(directory.resolve("trace"));
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 41032, 128773)));

        List<String> lines = record(directory.resolve("trace"));
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).contains("\"schemaVersion\"");
        assertThat(lines.get(1))
                .contains("\"kind\":\"census\"")
                .contains("\"state\":\"bound\"")
                .contains("\"generationId\":\"generation-a\"")
                .contains("\"artifactCount\":41032")
                .contains("\"linkCount\":128773");
    }

    @Test
    void aSecondCallWritesNothing() throws Exception {
        CallTraceRecorder recorder = open(directory.resolve("trace"));
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 1, 1)));
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.bound("generation-b", 2, 2)));
        recorder.recordCensus(TraceCensus.fromAttempt(null));

        List<String> lines = record(directory.resolve("trace"));
        assertThat(lines).hasSize(2);
        assertThat(lines.get(1)).contains("generation-a").doesNotContain("generation-b");
    }

    @Test
    void aNullCensusWritesNothingAndIsNotAnUnavailableLine() throws Exception {
        // "No census" is the ABSENCE of a line. A null argument must not be quietly promoted into
        // an `unavailable` measurement -- that is FR-012 collapsing into FR-007.
        CallTraceRecorder recorder = open(directory.resolve("trace"));
        recorder.recordCensus(null);
        assertThat(record(directory.resolve("trace"))).hasSize(1);
    }

    // --- afterSeq, both cases -------------------------------------------------------------------

    @Test
    void afterSeqIsZeroWhenNoEntryPrecedesTheCensus() throws Exception {
        // The ordinary production shape: `initialize` is the first attempt and precedes every
        // tools/call.
        CallTraceRecorder recorder = open(directory.resolve("trace"));
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.unbound()));
        assertThat(record(directory.resolve("trace")).get(1)).contains("\"afterSeq\":0");
    }

    @Test
    void afterSeqNamesTheLastEntryWrittenBeforeTheCensus() throws Exception {
        // FR-004's NON-zero case, which the production ordering would never exercise on its own.
        CallTraceRecorder recorder = open(directory.resolve("trace"));
        call(recorder, "search_artifacts");
        call(recorder, "get_artifact");
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.unbound()));

        List<String> lines = record(directory.resolve("trace"));
        assertThat(lines).hasSize(4);
        assertThat(lines.get(3)).contains("\"kind\":\"census\"").contains("\"afterSeq\":2");
    }

    @Test
    void entriesWrittenAfterTheCensusStillCountFromTheirOwnSequence() throws Exception {
        // The census must not disturb the entry sequence: `seq` is FR-004's no-gap contract.
        CallTraceRecorder recorder = open(directory.resolve("trace"));
        call(recorder, "search_artifacts");
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.unbound()));
        call(recorder, "get_artifact");

        List<String> lines = record(directory.resolve("trace"));
        assertThat(lines.get(1)).contains("\"seq\":1");
        assertThat(lines.get(3)).contains("\"seq\":2");
    }

    // --- best effort ----------------------------------------------------------------------------

    @Test
    void aDisabledRecorderWritesNoCensusAndReadsNoClock() {
        // FR-008's inert-disabled property, preserved: the clock THROWS if read.
        CallTraceRecorder disabled = CallTraceRecorder.open(
                new CallTraceConfig(null, null),
                () -> {
                    throw new IllegalStateException("the disabled path must not read the clock");
                },
                new PrintStream(err, true, StandardCharsets.UTF_8), null);
        assertThat(disabled.enabled()).isFalse();
        disabled.recordCensus(TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 1, 1)));
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void anUnwritableRecordLeavesTheRecordValidAndCensusless() throws Exception {
        CallTraceRecorder recorder = open(directory.resolve("trace"));
        // Delete the file underneath the recorder: the append fails, the failure is swallowed, and
        // the tool call is unaffected.
        try (var files = Files.list(directory.resolve("trace"))) {
            Files.delete(files.findFirst().orElseThrow());
        }
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 1, 1)));
        // No exception escaped, and a later tool call is still accepted without throwing.
        call(recorder, "search_artifacts");
    }

    @Test
    void theOnceTokenIsSpentEvenWhenTheAppendFails() throws Exception {
        // If the token were spent only on SUCCESS, a later attempt would write a line claiming to
        // be the first status observation of the session. Recreate the file after the failed
        // append so a second call COULD write, and assert it does not.
        Path destination = directory.resolve("trace");
        CallTraceRecorder recorder = open(destination);
        Path file;
        try (var files = Files.list(destination)) {
            file = files.findFirst().orElseThrow();
        }
        String header = Files.readAllLines(file, StandardCharsets.UTF_8).get(0);
        Files.delete(file);
        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.bound("generation-a", 1, 1)));
        Files.writeString(file, header + "\n", StandardCharsets.UTF_8);

        recorder.recordCensus(TraceCensus.fromAttempt(CensusFixtures.bound("generation-b", 2, 2)));
        assertThat(Files.readAllLines(file, StandardCharsets.UTF_8))
                .as("the second attempt is not the first and must not claim to be")
                .hasSize(1);
    }
}
