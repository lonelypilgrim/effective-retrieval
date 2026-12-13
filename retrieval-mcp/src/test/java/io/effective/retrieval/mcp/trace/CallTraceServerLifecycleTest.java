package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-011, FR-011b) at the PROCESS boundary.
 *
 * <p>{@code CallTraceRecorderTest} cannot reach this: a recorder constructed per call would satisfy
 * every one of its assertions in isolation while re-minting the session id, pinning {@code seq} at
 * 1 and delaying the header until the first call. Only a run of the real server loop shows that
 * config and recorder are server-lifetime.
 */
class CallTraceServerLifecycleTest {

    @Test
    void aServerThatHandlesZeroToolCallsStillLeavesOneHeaderOnlyRecord(@TempDir Path dir)
            throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");

        List<String> lines = run.recordLines();
        // FR-011b's property is "a record EXISTS and records no calls", and that is what is
        // asserted. Feature 381 added a per-session census line, which an `initialize` frame now
        // produces -- so a bare hasSize(1) would be pinning the line COUNT, a fact FR-011b never
        // claimed, rather than the zero-call property it does. Every line after the header must
        // still be a non-entry line of an allowlisted kind; a stray entry, or a kind outside the
        // closed set, fails here exactly as before.
        assertThat(lines).as("a missing file and an empty file are both wrong").isNotEmpty();
        for (int i = 1; i < lines.size(); i++) {
            JsonNode line = ResponseJson.mapper().readTree(lines.get(i));
            assertThat(line.path("kind").asText()).isIn(TraceSummariser.LINE_KINDS);
            assertThat(line.path("kind").asText()).isNotEqualTo(TraceEntry.KIND);
        }
        JsonNode header = run.header();
        // FR-019: a RELATION, not a literal. The version a producer writes must be the producer's
        // own constant AND a member of the reader's declared supported set. Re-pinning this to a
        // new literal after a bump is the same defect at a new value -- feature 378 measured 74
        // such sites propagating from ONE bump, and feature 380's fold wrote a fresh pin one line
        // below the one it was fixing.
        assertThat(header.path("schemaVersion").asInt()).isEqualTo(TraceHeader.SCHEMA_VERSION);
        assertThat(TraceSummariser.SUPPORTED_SCHEMA_VERSIONS).contains(TraceHeader.SCHEMA_VERSION);
        assertThat(header.path("captureLevel").asText()).isEqualTo("shape-only");
        assertThat(header.path("enabledBy").asText()).isEqualTo("env");
        assertThat(run.entries()).isEmpty();
    }

    @Test
    void oneSessionFileCoversTheWholeRunWithContinuousSequenceNumbers(@TempDir Path dir)
            throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"),
                TraceServerFixture.call(2, "get_tool_docs", "{}"),
                TraceServerFixture.call(3, "get_tool_docs", "{}"),
                TraceServerFixture.call(4, "get_tool_docs", "{}"));

        try (var stream = Files.list(dir)) {
            assertThat(stream.filter(p -> p.toString().endsWith(".jsonl")).count())
                    .as("a per-call recorder would leave four files")
                    .isEqualTo(1);
        }
        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(4);
        assertThat(entries.stream().map(e -> e.path("seq").asInt()).toList())
                .as("a per-call recorder would pin every seq at 1")
                .containsExactly(1, 2, 3, 4);
    }

    @Test
    void theHeaderIsWrittenBeforeAnyCallIsHandled(@TempDir Path dir) throws Exception {
        // The header's timestamp comes from the first clock read; every entry's duration comes
        // from later reads. With a stepping clock the ordering is exact rather than incidental.
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                new TraceServerFixture.SteppingClock(100L, 10L),
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        assertThat(run.header().path("startedAtEpochMs").asLong()).isEqualTo(100L);
        assertThat(run.entries()).hasSize(1);
    }

    @Test
    void twoServerRunsProduceTwoDistinctSessionFiles(@TempDir Path dir) throws Exception {
        TraceServerFixture.traced(dir, TraceServerFixture.call(1, "get_tool_docs", "{}"));
        TraceServerFixture.traced(dir, TraceServerFixture.call(1, "get_tool_docs", "{}"));

        try (var stream = Files.list(dir)) {
            assertThat(stream.filter(p -> p.toString().endsWith(".jsonl")).count()).isEqualTo(2);
        }
    }

    @Test
    void theSessionIdInTheHeaderMatchesTheFilename(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        assertThat(run.recordFile().getFileName().toString())
                .isEqualTo(run.header().path("sessionId").asText() + ".jsonl");
    }

    @Test
    void theTraceDirectoryIsCreatedWhenItDoesNotYetExist(@TempDir Path dir) throws Exception {
        Path nested = dir.resolve("a").resolve("b");

        TraceServerFixture.Run run = TraceServerFixture.run(nested,
                new TraceServerFixture.SteppingClock(1L, 1L), TraceServerFixture.gateway(),
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        assertThat(Files.isDirectory(nested)).isTrue();
        assertThat(run.entries()).hasSize(1);
    }
}
