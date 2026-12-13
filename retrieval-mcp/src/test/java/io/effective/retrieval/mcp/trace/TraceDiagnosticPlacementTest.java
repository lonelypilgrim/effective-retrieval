package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-022a, FR-004, research D14): where a mid-session diagnostic goes.
 *
 * <p>The header cannot carry it, because the header is line 1 and no line is ever rewritten. So a
 * post-header diagnostic is either an appended line or nothing -- and it is emitted out of band
 * either way. The load-bearing assertion is that the header comes back BYTE-unchanged: a rewrite
 * would break FR-004's promise that only the final entry can be damaged.
 */
class TraceDiagnosticPlacementTest {

    private record Opened(CallTraceRecorder recorder, ByteArrayOutputStream err, Path file) {
    }

    private static Opened open(Path dir) throws Exception {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        CallTraceRecorder recorder = CallTraceRecorder.open(
                new CallTraceConfig(dir, CallTraceConfig.ENABLED_BY_ENV),
                new TraceServerFixture.SteppingClock(1_000L, 5L), err, "gen-1");
        try (var stream = Files.list(dir)) {
            Path file = stream.filter(p -> p.toString().endsWith(".jsonl")).findFirst().orElseThrow();
            return new Opened(recorder, errBytes, file);
        }
    }

    private static void record(CallTraceRecorder recorder, String tool) {
        recorder.record(tool, TraceEntry.OUTCOME_OK, null, ArgumentShape.empty(),
                "0".repeat(32), null, 1L, 10L, false, "gen-1");
    }

    @Test
    void aMidSessionWriteFailureLeavesTheHeaderByteUnchanged(@TempDir Path dir) throws Exception {
        Opened opened = open(dir);
        record(opened.recorder(), "get_tool_docs");
        String headerBefore = Files.readAllLines(opened.file(), StandardCharsets.UTF_8).get(0);

        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("r--r--r--"));
        record(opened.recorder(), "search_source");
        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("rw-r--r--"));

        String headerAfter = Files.readAllLines(opened.file(), StandardCharsets.UTF_8).get(0);
        assertThat(headerAfter)
                .as("the header is never rewritten, not even to carry a diagnostic (FR-004)")
                .isEqualTo(headerBefore);
    }

    @Test
    void aMidSessionWriteFailureEmitsExactlyOneOutOfBandDiagnostic(@TempDir Path dir) throws Exception {
        Opened opened = open(dir);
        record(opened.recorder(), "get_tool_docs");

        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("r--r--r--"));
        record(opened.recorder(), "search_source");
        record(opened.recorder(), "search_source");
        record(opened.recorder(), "search_source");
        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("rw-r--r--"));

        long emissions = opened.err().toString(StandardCharsets.UTF_8).lines()
                .filter(line -> line.contains(TraceDiagnosticCodes.WRITE_FAILED))
                .count();
        assertThat(emissions).as("once per session, not once per failed call").isEqualTo(1);
    }

    @Test
    void theRecorderGoesSilentRatherThanRetryingAfterAFailure(@TempDir Path dir) throws Exception {
        Opened opened = open(dir);
        record(opened.recorder(), "get_tool_docs");

        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("r--r--r--"));
        record(opened.recorder(), "search_source");
        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("rw-r--r--"));
        record(opened.recorder(), "search_artifacts");

        List<String> lines = Files.readAllLines(opened.file(), StandardCharsets.UTF_8);
        assertThat(opened.recorder().enabled()).isFalse();
        assertThat(lines)
                .as("the record ends at the last successful append; it does not resume")
                .hasSize(2);
    }

    @Test
    void everySurvivingLineStillParses(@TempDir Path dir) throws Exception {
        Opened opened = open(dir);
        record(opened.recorder(), "get_tool_docs");
        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("r--r--r--"));
        record(opened.recorder(), "search_source");
        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("rw-r--r--"));

        for (String line : Files.readAllLines(opened.file(), StandardCharsets.UTF_8)) {
            assertThat(ResponseJson.mapper().readTree(line).isObject()).isTrue();
        }
    }

    @Test
    void aFailedWriteNeverThrowsAtTheCaller(@TempDir Path dir) throws Exception {
        Opened opened = open(dir);
        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("r--r--r--"));

        // The point of FR-010 in one line: this call must return normally.
        record(opened.recorder(), "search_source");

        Files.setPosixFilePermissions(opened.file(), PosixFilePermissions.fromString("rw-r--r--"));
        assertThat(opened.err().toString(StandardCharsets.UTF_8))
                .contains(TraceDiagnosticCodes.WRITE_FAILED);
    }

    @Test
    void anAppendedDiagnosticLineIsShapedSoAReaderCanSkipIt() throws Exception {
        // The append is best effort -- when the destination has become unwritable it fails too, so
        // the SHAPE is pinned here and the summariser's tolerance of it in TraceMalformedInputTest.
        var node = ResponseJson.mapper().readTree(ResponseJson.toJsonRaw(
                TraceDiagnosticLine.of(TraceDiagnosticCodes.WRITE_FAILED, 42L, 3)));

        assertThat(node.path("kind").asText()).isEqualTo("diagnostic");
        assertThat(node.path("code").asText()).isEqualTo("trace.write_failed");
        assertThat(node.path("atEpochMs").asLong()).isEqualTo(42L);
        assertThat(node.path("afterSeq").asInt()).isEqualTo(3);
    }
}
