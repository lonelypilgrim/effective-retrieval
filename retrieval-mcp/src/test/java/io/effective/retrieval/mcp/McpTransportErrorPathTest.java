package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 445 (SURF-04): the frame-failure arm of {@link McpServerMain#serve} handles a failing output
 * like every other write failure, and a frame cut off by EOF is named on stderr. Either way, the framed
 * {@code -32700} still reaches a working stdout.
 *
 * <p>Each case asserts the exit code, the exact stderr line with its cause tokens, and the stdout
 * structure, which is either Content-Length frames or nothing.
 */
class McpTransportErrorPathTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private record Run(int exit, List<String> stderr, byte[] stdout) {}

    private static Run serve(String input, OutputStream out) {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        int exit = McpServerMain.serve(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), out, err,
                McpServerMain.gatewayWithRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of())));
        // Every line counts, blank ones too: FR-004 asks for the exact stderr line count.
        String text = errBytes.toString(StandardCharsets.UTF_8);
        List<String> lines = text.isEmpty() ? List.of() : List.of(text.split("\\R", -1)).subList(0,
                text.split("\\R", -1).length - (text.endsWith("\n") ? 1 : 0));
        return new Run(exit, lines, out instanceof ByteArrayOutputStream b ? b.toByteArray() : new byte[0]);
    }

    private static Run serve(String input) {
        return serve(input, new ByteArrayOutputStream());
    }

    /** An output whose every write fails, the way a closed stdout pipe does. */
    private static OutputStream closedOutput() {
        return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("Broken pipe");
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                throw new IOException("Broken pipe");
            }
        };
    }

    /** Asserts that stdout is exactly one Content-Length-framed {@code -32700} with a null id. */
    private static void assertOneFramedParseError(byte[] stdout) throws Exception {
        assertOneFramedParseError(stdout, null);
    }

    /** As above, and when {@code message} is non-null the client-visible error message equals it. */
    private static void assertOneFramedParseError(byte[] stdout, String message) throws Exception {
        String text = new String(stdout, StandardCharsets.UTF_8);
        int headerEnd = text.indexOf("\r\n\r\n");
        assertThat(headerEnd).as("stdout is framed").isPositive();
        int length = Integer.parseInt(text.substring("Content-Length: ".length(), headerEnd).trim());
        byte[] body = java.util.Arrays.copyOfRange(stdout, headerEnd + 4, headerEnd + 4 + length);
        assertThat(headerEnd + 4 + length).as("exactly one frame and nothing after it").isEqualTo(stdout.length);
        JsonNode error = JSON.readTree(body);
        assertThat(error.path("id").isNull()).isTrue();
        assertThat(error.path("error").path("code").asInt()).isEqualTo(-32700);
        if (message != null) {
            assertThat(error.path("error").path("message").asText()).isEqualTo(message);
        }
    }

    @Test
    void aClosedOutputOnTheParseErrorPathIsAWriteFailureNotAnEscape() {
        Run run = serve("Content-Length: abc\r\n\r\n", closedOutput());

        assertThat(run.exit()).isEqualTo(1);
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("write failure").contains("Broken pipe")
                .contains("invalid Content-Length");
    }

    @Test
    void aMalformedCompleteFrameStillGetsTheFramedParseErrorAndIsNotCalledTruncated() throws Exception {
        Run run = serve("Content-Length: abc\r\n\r\n");

        assertThat(run.exit()).isZero();
        assertOneFramedParseError(run.stdout());
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("parse/frame failure").doesNotContain("truncated");
    }

    @Test
    void eofAfterAHeaderLineIsATruncatedFrame() throws Exception {
        Run run = serve("Content-Length: 40\r\n");

        assertThat(run.exit()).isZero();
        assertOneFramedParseError(run.stdout(), "Parse error: truncated headers");
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("truncated frame at EOF").contains("truncated headers");
    }

    @Test
    void eofInsideTheBodyIsATruncatedFrame() throws Exception {
        Run run = serve("Content-Length: 40\r\n\r\n{\"jsonrpc\"");

        assertThat(run.exit()).isZero();
        assertOneFramedParseError(run.stdout(), "Parse error: incomplete frame body");
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("truncated frame at EOF").contains("incomplete frame body");
    }

    @Test
    void eofInsideAHeaderLineIsATruncatedFrame() throws Exception {
        Run run = serve("Content-Lengt");

        assertThat(run.exit()).isZero();
        assertOneFramedParseError(run.stdout(), "Parse error: truncated headers");
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("truncated frame at EOF").contains("truncated headers");
    }

    @Test
    void emptyOrBlankInputIsACleanEofWithNothingOnStdout() {
        for (String input : List.of("", "\r\n\n\r\n")) {
            Run run = serve(input);

            assertThat(run.exit()).as(input).isZero();
            assertThat(run.stdout()).as(input).isEmpty();
            assertThat(run.stderr()).as(input).hasSize(1);
            assertThat(run.stderr().get(0)).as(input).contains("clean EOF");
        }
    }

    @Test
    void aTruncatedFrameWithAClosedOutputNamesBoth() {
        Run run = serve("Content-Length: 40\r\n\r\n{", closedOutput());

        assertThat(run.exit()).isEqualTo(1);
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("write failure").contains("truncated frame at EOF");
    }

    @Test
    void oversizedHeadersStayAMalformedFrameEvenWhenEofFollows() throws Exception {
        Run run = serve("X-Pad: " + "a".repeat(9000));

        assertThat(run.exit()).isZero();
        assertOneFramedParseError(run.stdout());
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("parse/frame failure").contains("headers exceed maximum size")
                .doesNotContain("truncated");
    }

    @Test
    void anUnterminatedZeroLengthHeaderIsTruncatedNotAnEmptyFrame() throws Exception {
        Run run = serve("Content-Length: 0\r\n");

        assertThat(run.exit()).isZero();
        assertOneFramedParseError(run.stdout());
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("truncated frame at EOF").contains("truncated headers");
    }

    @Test
    void anOversizedJsonLineWithAClosedOutputIsAWriteFailure() {
        Run run = serve("{" + "a".repeat(McpServerMain.MAX_FRAME_BYTES + 1), closedOutput());

        assertThat(run.exit()).isEqualTo(1);
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("write failure").contains("frame exceeds maximum message size")
                .doesNotContain("truncated");
    }

    @Test
    void aFinalJsonLineWithNoNewlineIsServedThenCleanEof() throws Exception {
        Run run = serve("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");

        assertThat(run.exit()).isZero();
        JsonNode response = JSON.readTree(new String(run.stdout(), StandardCharsets.UTF_8).trim());
        assertThat(response.path("id").asInt()).isEqualTo(1);
        assertThat(response.has("result")).isTrue();
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("clean EOF").doesNotContain("truncated");
    }

    @Test
    void eofInsideTheHeaderTerminatorIsATruncatedFrame() throws Exception {
        Run run = serve("Content-Length: 5\r\n\r");

        assertThat(run.exit()).isZero();
        assertOneFramedParseError(run.stdout(), "Parse error: truncated headers");
        assertThat(run.stderr()).hasSize(1);
        assertThat(run.stderr().get(0)).contains("truncated frame at EOF");
    }

    @Test
    void aNonHeaderLineBeforeEofIsGarbageNotTruncation() throws Exception {
        // Garbage on the wrong transport ("[1]" is a batch, "hello" is nothing, or a non-header line after a
        // header) is a malformed frame, so an operator can still tell it apart from a client that died mid-header.
        for (String input : List.of("[1]\n", "hello\n", "Content-Length: 5\r\nnot a header\r\n")) {
            Run run = serve(input);

            assertThat(run.exit()).as(input).isZero();
            assertOneFramedParseError(run.stdout(), "Parse error: malformed headers");
            assertThat(run.stderr()).as(input).hasSize(1);
            assertThat(run.stderr().get(0)).as(input).contains("parse/frame failure").doesNotContain("truncated");
        }
    }
}
