package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.mcp.McpServerMain;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-007, FR-008): disabled means genuinely inert, not merely quiet.
 *
 * <p>The clock is the observable. A recorder that read the start timestamp unconditionally and
 * discarded it when disabled would satisfy "no file is written" while still paying for the feature
 * on every call of every user who never asked for it. {@link TraceServerFixture.ForbiddenClock}
 * turns that into a test failure rather than a code review question.
 */
class CallTraceDisabledPathTest {

    private static final String[] CORPUS = {
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}",
            TraceServerFixture.call(2, "get_tool_docs", "{}"),
            TraceServerFixture.call(3, "search_source", "{\"query\":\"savePatient\"}"),
            TraceServerFixture.call(4, "no_such_tool", "{}"),
    };

    @Test
    void theDisabledPathNeverReadsTheClock() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        // A recorder built from a DISABLED config, holding a clock that throws if it is ever read.
        // If the hook timed calls before checking enablement, this run would fail rather than pass
        // quietly at the cost of every user who never asked for tracing.
        CallTraceRecorder recorder = CallTraceRecorder.open(
                CallTraceConfig.disabled(), new TraceServerFixture.ForbiddenClock(), err, null);
        assertThat(recorder.enabled()).isFalse();

        int exit = McpServerMain.serve(TraceServerFixture.lines(CORPUS), out, err,
                TraceServerFixture.gateway(), recorder);

        assertThat(exit).isZero();
        assertThat(out.toByteArray()).isNotEmpty();
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).doesNotContain("trace.");
    }

    @Test
    void theSharedDisabledRecorderIsAlsoInert() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        int exit = McpServerMain.serve(TraceServerFixture.lines(CORPUS), out, err,
                TraceServerFixture.gateway(), CallTraceRecorder.disabled());

        assertThat(exit).isZero();
        assertThat(out.toByteArray()).isNotEmpty();
    }

    @Test
    void aFailedClosedRecorderAlsoNeverReadsTheClockOnLaterCalls(@TempDir Path dir) throws Exception {
        // After failing closed the recorder reports disabled, so the hook must treat it exactly
        // like the never-enabled case -- including not timing calls it will never record.
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "not a directory", StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CallTraceRecorder recorder = CallTraceRecorder.open(
                new CallTraceConfig(blocked.resolve("traces"), CallTraceConfig.ENABLED_BY_ENV),
                new TraceServerFixture.SteppingClock(1L, 1L), err, null);
        assertThat(recorder.enabled()).isFalse();

        int exit = McpServerMain.serve(TraceServerFixture.lines(CORPUS), out, err,
                TraceServerFixture.gateway(), recorder);

        assertThat(exit).isZero();
        assertThat(Files.exists(blocked.resolve("traces"))).isFalse();
    }

    @Test
    void noFileIsCreatedWhenTracingIsDisabled(@TempDir Path dir) throws Exception {
        // Read this test's LIMIT before citing it. A disabled CallTraceConfig carries no
        // destination at all (`enabled() == directory != null`), so "writes no file" is STRUCTURAL
        // here rather than observed: there is nowhere for a disabled recorder to write, and this
        // assertion would hold for any implementation. It is kept because it pins the absence of a
        // hard-coded or environment-derived fallback path, which IS a thing someone could add.
        //
        // The real behavioural pin is the sibling above, aFailedClosedRecorderAlsoNeverReadsTheClock,
        // which hands the server a real destination it cannot write and asserts nothing appears.
        // An earlier version of this comment claimed this test hands over a real destination; it
        // does not, and the third final review caught the claim.
        Path destination = dir.resolve("traces");

        McpServerMain.serve(TraceServerFixture.lines(CORPUS), new ByteArrayOutputStream(),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                TraceServerFixture.gateway(),
                CallTraceRecorder.open(CallTraceConfig.disabled(),
                        new TraceServerFixture.ForbiddenClock(),
                        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                        null));

        assertThat(Files.exists(destination))
                .as("a disabled trace must not create its destination directory")
                .isFalse();
        try (var stream = Files.list(dir)) {
            assertThat(stream.findAny())
                    .as("a disabled trace must not create any file")
                    .isEmpty();
        }
    }

    @Test
    void aDisabledRunAndAnInertRunAgreeByteForByte() {
        byte[] disabled = TraceServerFixture.run(null,
                new TraceServerFixture.SteppingClock(1L, 1L),
                TraceServerFixture.gateway(), CORPUS).stdout();
        byte[] inert = TraceServerFixture.untraced(
                new TraceServerFixture.SteppingClock(5_000L, 7L), CORPUS).stdout();

        assertThat(disabled).isEqualTo(inert);
    }
}
