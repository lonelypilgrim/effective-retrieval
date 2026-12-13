package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Shared harness for the server-level trace tests (feature 370).
 *
 * <p>Drives the real {@link McpServerMain#serve} loop in process with a recorder the test owns, so
 * every server-level property -- header on start, field completeness, byte identity, generation
 * stamping, diagnostic placement -- is asserted against the actual call path rather than against a
 * unit stub. A stub here would let a mis-wired hook pass.
 */
final class TraceServerFixture {

    /** A clock that advances by a fixed step per read, so durations are exact rather than flaky. */
    static final class SteppingClock implements LongSupplier {
        private final AtomicLong now;
        private final long step;

        SteppingClock(long start, long step) {
            this.now = new AtomicLong(start);
            this.step = step;
        }

        @Override
        public long getAsLong() {
            return now.getAndAdd(step);
        }
    }

    /** A clock that fails the test if it is ever read -- used to prove the disabled path is inert. */
    static final class ForbiddenClock implements LongSupplier {
        @Override
        public long getAsLong() {
            throw new AssertionError("the clock was read on the disabled trace path (FR-008)");
        }
    }

    private TraceServerFixture() {
    }

    static McpToolGateway gateway() {
        // gatewayForTier is the PUBLIC seam feature 177 added for cross-module tests; the
        // runtime-factory overload is package-private and unreachable from this subpackage.
        return McpServerMain.gatewayForTier(true);
    }

    /** A newline-delimited {@code tools/call} request. */
    static String call(int id, String tool, String argumentsJson) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{"
                + "\"name\":\"" + tool + "\",\"arguments\":" + argumentsJson + "}}";
    }

    static InputStream lines(String... requests) {
        return new ByteArrayInputStream(
                (String.join("\n", requests) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    /** Result of one in-process server run. */
    record Run(byte[] stdout, String stderr, Path traceDirectory) {

        List<String> recordLines() throws IOException {
            Path file = recordFile();
            return file == null ? List.of() : Files.readAllLines(file, StandardCharsets.UTF_8);
        }

        Path recordFile() throws IOException {
            if (traceDirectory == null || !Files.isDirectory(traceDirectory)) {
                return null;
            }
            try (var stream = Files.list(traceDirectory)) {
                return stream.filter(p -> p.toString().endsWith(".jsonl")).findFirst().orElse(null);
            }
        }

        /** Entry lines only, header and appended diagnostics excluded. */
        List<JsonNode> entries() throws IOException {
            List<JsonNode> entries = new ArrayList<>();
            List<String> lines = recordLines();
            for (int i = 1; i < lines.size(); i++) {
                JsonNode node = ResponseJson.mapper().readTree(lines.get(i));
                if (TraceEntry.KIND.equals(node.path("kind").asText())) {
                    entries.add(node);
                }
            }
            return entries;
        }

        JsonNode header() throws IOException {
            List<String> lines = recordLines();
            return lines.isEmpty() ? null : ResponseJson.mapper().readTree(lines.get(0));
        }

        String rawRecord() throws IOException {
            Path file = recordFile();
            return file == null ? "" : Files.readString(file, StandardCharsets.UTF_8);
        }

        String stdoutText() {
            return new String(stdout, StandardCharsets.UTF_8);
        }
    }

    /** Runs the server with tracing enabled into {@code directory}. */
    static Run traced(Path directory, LongSupplier clock, String... requests) {
        return run(directory, clock, gateway(), requests);
    }

    static Run traced(Path directory, String... requests) {
        return traced(directory, new SteppingClock(1_000L, 5L), requests);
    }

    static Run run(Path directory, LongSupplier clock, McpToolGateway gateway, String... requests) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        // Mirror production: serve() reads the bound generation for the header before the loop.
        // Passing null here instead would make the fixture disagree with the code it exercises.
        // Mirrors production exactly: the trace label, never the supplier (features 370 C1, 442).
        String generationAtStart = gateway.traceGenerationOrNull();
        CallTraceRecorder recorder = directory == null
                ? CallTraceRecorder.disabled()
                : CallTraceRecorder.open(
                        new CallTraceConfig(directory, CallTraceConfig.ENABLED_BY_ENV),
                        clock, err, generationAtStart);
        McpServerMain.serve(lines(requests), out, err, gateway, recorder);
        return new Run(out.toByteArray(), errBytes.toString(StandardCharsets.UTF_8), directory);
    }

    /** Runs the server with tracing off, for the byte-identity comparison arm. */
    static Run untraced(LongSupplier clock, String... requests) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        McpServerMain.serve(lines(requests), out, err, gateway(), CallTraceRecorder.disabled());
        return new Run(out.toByteArray(), errBytes.toString(StandardCharsets.UTF_8), null);
    }
}
