package io.effective.retrieval.mcp.trace;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (SC-001, SC-002, research D9): observe-only, proved on SERIALIZED BYTES.
 *
 * <p>Three arms over one request corpus: capture inert, tracing disabled, tracing enabled. The
 * comparison is on the raw stdout stream rather than on parsed objects, because that is the only
 * form that catches key-order and whitespace drift -- and key order is exactly what feature 188 had
 * to fix once already.
 */
class CallTraceByteIdentityTest {

    private static final String[] CORPUS = {
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}",
            TraceServerFixture.call(3, "get_tool_docs", "{}"),
            TraceServerFixture.call(4, "search_source", "{\"query\":\"savePatient\"}"),
            TraceServerFixture.call(5, "no_such_tool", "{}"),
            TraceServerFixture.call(6, "search_artifacts", "{\"query\":\"Patient\",\"bogusKey\":1}"),
    };

    @Test
    void enabledAndDisabledAndInertAllProduceIdenticalResponseBytes(@TempDir Path dir) {
        byte[] inert = TraceServerFixture.untraced(
                new TraceServerFixture.SteppingClock(1_000L, 5L), CORPUS).stdout();
        byte[] disabled = TraceServerFixture.run(
                null, new TraceServerFixture.SteppingClock(9_000L, 3L),
                TraceServerFixture.gateway(), CORPUS).stdout();
        byte[] enabled = TraceServerFixture.traced(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), CORPUS).stdout();

        assertThat(disabled).isEqualTo(inert);
        assertThat(enabled)
                .as("enabling the trace must not move a single byte of the response")
                .isEqualTo(inert);
    }

    @Test
    void theEnabledArmActuallyWroteARecord(@TempDir Path dir) throws Exception {
        // Guards the guard: if tracing silently failed to record, byte identity would hold
        // trivially and this test would certify nothing.
        TraceServerFixture.Run run = TraceServerFixture.traced(dir, CORPUS);

        assertThat(run.entries()).isNotEmpty();
    }

    @Test
    void enabledButUnwritableIsAlsoByteIdentical(@TempDir Path dir) throws Exception {
        // The failure path must be as invisible to the caller as the success path (FR-010).
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "not a directory", StandardCharsets.UTF_8);

        byte[] inert = TraceServerFixture.untraced(
                new TraceServerFixture.SteppingClock(1_000L, 5L), CORPUS).stdout();
        byte[] unwritable = TraceServerFixture.run(blocked.resolve("traces"),
                new TraceServerFixture.SteppingClock(1L, 1L),
                TraceServerFixture.gateway(), CORPUS).stdout();

        assertThat(unwritable).isEqualTo(inert);
    }

    @Test
    void aRejectedCallIsAlsoByteIdenticalAcrossArms(@TempDir Path dir) {
        String[] rejection = {TraceServerFixture.call(1, "search_artifacts",
                "{\"query\":\"Patient\",\"definitelyUnknown\":true}")};

        byte[] inert = TraceServerFixture.untraced(
                new TraceServerFixture.SteppingClock(1_000L, 5L), rejection).stdout();
        byte[] enabled = TraceServerFixture.traced(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), rejection).stdout();

        assertThat(enabled).isEqualTo(inert);
    }
}
