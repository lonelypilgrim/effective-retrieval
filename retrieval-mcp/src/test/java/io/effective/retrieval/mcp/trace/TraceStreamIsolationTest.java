package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-022a): a trace diagnostic never reaches the protocol stream or a tool result.
 *
 * <p>Byte identity (SC-002) does not cover this on its own: a diagnostic printed to stdout would
 * ADD bytes rather than change existing ones, and a naive comparison of parsed responses would miss
 * an unframed line entirely. On a stdio transport stdout IS the protocol, so this is a correctness
 * property, not tidiness.
 */
class TraceStreamIsolationTest {

    private static final String[] CORPUS = {
            TraceServerFixture.call(1, "get_tool_docs", "{}"),
            TraceServerFixture.call(2, "search_source", "{\"query\":\"savePatient\"}"),
    };

    @Test
    void everyStdoutLineIsFramedJsonRpcWhenTracingIsEnabled(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir, CORPUS);

        for (String line : run.stdoutText().split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode node = ResponseJson.mapper().readTree(line);
            assertThat(node.path("jsonrpc").asText())
                    .as("an unframed line on stdout corrupts the transport")
                    .isEqualTo("2.0");
        }
    }

    @Test
    void aStartTimeTraceFailureGoesToStderrAndNeverToStdout(@TempDir Path dir) throws Exception {
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "not a directory", StandardCharsets.UTF_8);

        TraceServerFixture.Run run = TraceServerFixture.run(blocked.resolve("traces"),
                new TraceServerFixture.SteppingClock(1L, 1L), TraceServerFixture.gateway(), CORPUS);

        assertThat(run.stderr()).contains(TraceDiagnosticCodes.DEST_UNWRITABLE);
        assertThat(run.stdoutText()).doesNotContain(TraceDiagnosticCodes.DEST_UNWRITABLE);
        assertThat(run.stdoutText()).doesNotContain("trace.");
    }

    @Test
    void noToolResultCarriesATraceDiagnostic(@TempDir Path dir) throws Exception {
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "x", StandardCharsets.UTF_8);

        TraceServerFixture.Run run = TraceServerFixture.run(blocked.resolve("traces"),
                new TraceServerFixture.SteppingClock(1L, 1L), TraceServerFixture.gateway(), CORPUS);

        for (String line : run.stdoutText().split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode node = ResponseJson.mapper().readTree(line);
            String text = node.path("result").path("content").path(0).path("text").asText("");
            assertThat(text).doesNotContain("trace.");
        }
    }

    @Test
    void tracingDoesNotChangeTheAdvertisedToolList(@TempDir Path dir) {
        String[] listRequest = {"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"};

        byte[] untraced = TraceServerFixture.untraced(
                new TraceServerFixture.SteppingClock(1L, 1L), listRequest).stdout();
        byte[] traced = TraceServerFixture.traced(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), listRequest).stdout();

        assertThat(traced).isEqualTo(untraced);
    }
}
