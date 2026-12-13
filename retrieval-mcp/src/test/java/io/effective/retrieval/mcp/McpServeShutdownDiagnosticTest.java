package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 120 G2 (FR-008/FR-009 · SC-004): the MCP {@code serve} loop emits EXACTLY ONE concise line to
 * STDERR on each exit cause (clean EOF, parse/frame failure, read failure, write failure) and NEVER corrupts
 * the stdout JSON-RPC framing (constitution V). Each test drives {@link McpServerMain#serve} in-process with
 * crafted streams and asserts the stderr line count plus the structural stdout content.
 */
class McpServeShutdownDiagnosticTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * TG4 + EOF: a valid newline-delimited {@code initialize} request then EOF. The loop returns 0, stderr
     * carries exactly ONE non-blank line naming the EOF cause, and stdout parses as exactly ONE framed
     * JSON-RPC response (the initialize result) and nothing else.
     */
    @Test
    void cleanEofEmitsExactlyOneStderrLineAndNoStdoutDiagnostic() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        InputStream in = jsonLine("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");

        int exit = McpServerMain.serve(in, out, err, gateway());

        assertThat(exit).isEqualTo(0);
        List<String> stderrLines = nonBlankLines(errBytes);
        assertThat(stderrLines).hasSize(1);
        assertThat(stderrLines.get(0).toLowerCase()).contains("eof");
        // Stdout: exactly one framed JSON-RPC response (the initialize result), nothing unframed.
        List<JsonNode> responses = parseJsonLineResponses(out);
        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).path("id").asInt()).isEqualTo(1);
        assertThat(responses.get(0).has("result")).isTrue();
    }

    /**
     * TG4 + parse failure: a malformed Content-Length frame triggers a {@code FrameException}. The loop
     * returns 0, stdout parses as EXACTLY ONE framed {@code -32700} error with {@code id == null} (the framed
     * parse error is preserved — augment-not-replace), and stderr has exactly ONE line naming the parse cause.
     */
    @Test
    void frameExceptionEmitsExactlyOneStderrLineAndPreservesFramedParseError() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        // A Content-Length header with a non-numeric value → FrameException (CONTENT_LENGTH transport).
        InputStream in = new ByteArrayInputStream(
                "Content-Length: abc\r\n\r\n".getBytes(StandardCharsets.UTF_8));

        int exit = McpServerMain.serve(in, out, err, gateway());

        assertThat(exit).isEqualTo(0);
        List<JsonNode> responses = parseContentLengthResponses(out);
        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).path("id").isNull()).isTrue();
        assertThat(responses.get(0).path("error").path("code").asInt()).isEqualTo(-32700);
        List<String> stderrLines = nonBlankLines(errBytes);
        assertThat(stderrLines).hasSize(1);
        assertThat(stderrLines.get(0).toLowerCase()).contains("parse");
    }

    /**
     * Read failure: an input stream whose {@code read()} throws {@code IOException}. The loop returns 1 and
     * stderr has exactly ONE line naming the read-failure cause.
     */
    @Test
    void ioExceptionEmitsExactlyOneStderrLineAndReturnsOne() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        InputStream in = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("simulated read failure");
            }
        };

        int exit = McpServerMain.serve(in, out, err, gateway());

        assertThat(exit).isEqualTo(1);
        List<String> stderrLines = nonBlankLines(errBytes);
        assertThat(stderrLines).hasSize(1);
        assertThat(stderrLines.get(0).toLowerCase()).contains("read");
        assertThat(out.toByteArray()).isEmpty();
    }

    /**
     * Write failure: a valid {@code initialize} request that produces a response, but the stdout
     * {@code OutputStream} throws on write so {@code writeJson} raises {@code IllegalStateException}. The loop
     * exits non-zero with exactly ONE stderr line naming the write-failure cause (no duplicate line).
     */
    @Test
    void writeFailureEmitsExactlyOneStderrLineAndNonZeroExit() throws Exception {
        OutputStream out = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("simulated write failure");
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                throw new IOException("simulated write failure");
            }
        };
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        InputStream in = jsonLine("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");

        int exit = McpServerMain.serve(in, out, err, gateway());

        assertThat(exit).isNotEqualTo(0);
        List<String> stderrLines = nonBlankLines(errBytes);
        assertThat(stderrLines).hasSize(1);
        assertThat(stderrLines.get(0).toLowerCase()).contains("write");
    }

    private static McpToolGateway gateway() {
        return McpServerMain.gatewayWithRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of()));
    }

    private static InputStream jsonLine(String json) {
        return new ByteArrayInputStream((json + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> nonBlankLines(ByteArrayOutputStream err) {
        List<String> lines = new ArrayList<>();
        for (String line : err.toString(StandardCharsets.UTF_8).split("\\R")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        return lines;
    }

    /** Parses stdout as a sequence of newline-delimited JSON-RPC responses; fails if any line is unframed. */
    private static List<JsonNode> parseJsonLineResponses(ByteArrayOutputStream out) throws Exception {
        List<JsonNode> nodes = new ArrayList<>();
        for (String line : out.toString(StandardCharsets.UTF_8).split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            nodes.add(JSON.readTree(line));
        }
        return nodes;
    }

    /**
     * Parses stdout as a sequence of {@code Content-Length}-framed JSON-RPC responses; fails (throws) if the
     * bytes do not parse as exactly that, which would indicate unframed/corrupted stdout.
     */
    private static List<JsonNode> parseContentLengthResponses(ByteArrayOutputStream out) throws Exception {
        byte[] bytes = out.toByteArray();
        List<JsonNode> nodes = new ArrayList<>();
        int offset = 0;
        while (offset < bytes.length) {
            int headerEnd = indexOf(bytes, "\r\n\r\n".getBytes(StandardCharsets.UTF_8), offset);
            if (headerEnd < 0) {
                throw new AssertionError("stdout has trailing unframed bytes: "
                        + new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8));
            }
            String headers = new String(bytes, offset, headerEnd - offset, StandardCharsets.UTF_8);
            int length = -1;
            for (String line : headers.split("\\r?\\n")) {
                int sep = line.indexOf(':');
                if (sep > 0 && "content-length".equalsIgnoreCase(line.substring(0, sep).trim())) {
                    length = Integer.parseInt(line.substring(sep + 1).trim());
                }
            }
            if (length < 0) {
                throw new AssertionError("framed response missing Content-Length: " + headers);
            }
            int bodyStart = headerEnd + 4;
            nodes.add(JSON.readTree(new String(bytes, bodyStart, length, StandardCharsets.UTF_8)));
            offset = bodyStart + length;
        }
        return nodes;
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = from; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
