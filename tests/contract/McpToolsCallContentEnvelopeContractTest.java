package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Process-level subprocess contract test for the MCP 2024-11-05 tools/call envelope.
 *
 * <p>Spawns the distribution JAR as a real OS subprocess (same pattern as
 * {@code McpServeOperatorPathContractTest.invokeWithStdin}) and verifies that every
 * {@code tools/call} response is wrapped in {@code result.content[0].text} per the
 * protocol. This is the primary evidence record for spec FR-001.
 *
 * <p>Note: {@code malformedContentLengthFrameProducesParseErrorAndServerContinues} documents
 * a known scope limitation: the current {@code serve()} implementation exits the loop on
 * {@code FrameException}, so after a malformed frame the server terminates rather than
 * continuing to accept frames. The test verifies the error code IS returned, and notes
 * the loop-continues behavior as a follow-up item (T009 scope note; see REVIEW-FINDINGS.md).
 */
class McpToolsCallContentEnvelopeContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void toolsCallResponseWrapsResultInContentArray() throws Exception {
        // Given: a running MCP server (distribution JAR, serve command). The "uninitialized server"
        // assertion below requires repoRoot to be UNINDEXED; a sibling contract test that serves
        // index_project on repoRoot may leave a .effective-retrieval there (the serve process auto-binds
        // to it). Remove it first so this test is deterministic regardless of class execution order.
        deleteRecursively(repoRoot().resolve(".effective-retrieval"));
        // When: an external client sends initialize + notifications/initialized + tools/call index_status
        String stdin =
                // JSON-line framing: each message on its own line
                jsonLine("""
                        {"jsonrpc":"2.0","id":"init","method":"initialize","params":{}}
                        """)
                + jsonLine("""
                        {"jsonrpc":"2.0","method":"notifications/initialized","params":{}}
                        """)
                + jsonLine("""
                        {"jsonrpc":"2.0","id":"call-1","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect"}}}
                        """);

        ProcessResult result = invokeWithStdin(stdin, "serve");

        // Then: the index_status response wraps its payload in result.content[0]
        assertThat(result.exitCode()).isZero();
        List<JsonNode> responses = jsonLineResponses(result.stdout());
        // init response + tools/call response = 2 responses (notifications/initialized has no response)
        assertThat(responses).hasSizeGreaterThanOrEqualTo(2);

        // Find the tools/call response
        JsonNode callResponse = responses.stream()
                .filter(r -> "call-1".equals(r.path("id").textValue()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No tools/call response found in: " + result.stdout()));

        // Outer envelope shape: result.content[0].type == "text"
        JsonNode content = callResponse.path("result").path("content");
        assertThat(content.isArray()).as("result.content must be an array").isTrue();
        assertThat(content).hasSize(1);
        assertThat(content.get(0).path("type").textValue())
                .as("result.content[0].type must be \"text\"")
                .isEqualTo("text");

        // Inner text is non-null and parses to a JSON object
        String text = content.get(0).path("text").textValue();
        assertThat(text).as("result.content[0].text must be a non-null string").isNotNull();
        JsonNode innerPayload = JSON.readTree(text);
        assertThat(innerPayload.isObject()).as("inner text must parse to a JSON object").isTrue();

        // Inner payload contains expected index_status fields with meaningful values.
        // Default-uninitialized server: state == "NOT_INDEXED", freshness == "NOT_INDEXED",
        // artifactGenerationId == null. Assert exact values per REVIEW-5 §2 CRITICAL —
        // non-null/has-field checks alone are not sufficient.
        assertThat(innerPayload.path("state").textValue())
                .as("inner payload 'state' must equal NOT_INDEXED for uninitialized server")
                .isEqualTo("NOT_INDEXED");
        assertThat(innerPayload.path("freshness").textValue())
                .as("inner payload 'freshness' must equal NOT_INDEXED for uninitialized server")
                .isEqualTo("NOT_INDEXED");
        // 130: absent ≡ null (FR-018) — for an uninitialized server artifactGenerationId is null and
        // is therefore omitted from the compact payload. Absence is the representation of null; the
        // field must not be present with a non-null value.
        assertThat(!innerPayload.has("artifactGenerationId")
                || innerPayload.path("artifactGenerationId").isNull())
                .as("inner payload artifactGenerationId is absent (≡ null) for an uninitialized server")
                .isTrue();
    }

    @Test
    void toolsListResponseRetainsInlineInputSchema() throws Exception {
        // Given: a running MCP server
        // When: tools/list is sent
        String stdin = jsonLine("""
                {"jsonrpc":"2.0","id":"tools","method":"tools/list","params":{}}
                """);

        ProcessResult result = invokeWithStdin(stdin, "serve");

        // Then: each tool entry has an inline inputSchema object (no inputSchemaRef string)
        List<JsonNode> responses = jsonLineResponses(result.stdout());
        assertThat(responses).hasSize(1);
        JsonNode tools = responses.get(0).path("result").path("tools");
        assertThat(tools.isArray()).isTrue();
        assertThat(tools.size()).isGreaterThan(0);
        for (JsonNode tool : tools) {
            String name = tool.path("name").textValue();
            assertThat(tool.path("inputSchema").isObject())
                    .as("Tool %s must have inline inputSchema", name)
                    .isTrue();
            assertThat(tool.has("inputSchemaRef"))
                    .as("Tool %s must NOT have inputSchemaRef (should be inlined)", name)
                    .isFalse();
        }
    }

    @Test
    void initializeResponseUnaffectedByEnvelopeFix() throws Exception {
        // Given: a running MCP server
        // When: initialize is sent (NOT a tools/call — must NOT be wrapped)
        String stdin = jsonLine("""
                {"jsonrpc":"2.0","id":"init","method":"initialize","params":{}}
                """);

        ProcessResult result = invokeWithStdin(stdin, "serve");

        // Then: initialize response carries result.serverInfo.name at the outer level (unwrapped)
        List<JsonNode> responses = jsonLineResponses(result.stdout());
        assertThat(responses).hasSize(1);
        JsonNode initResponse = responses.get(0);
        assertThat(initResponse.path("id").textValue()).isEqualTo("init");
        // initialize is NOT a tools/call, so it is NOT wrapped in result.content
        assertThat(initResponse.path("result").path("serverInfo").path("name").textValue())
                .as("initialize result.serverInfo.name must be at the outer envelope level (not wrapped)")
                .isEqualTo("effective-retrieval");
        // No content array on initialize response
        assertThat(initResponse.path("result").has("content"))
                .as("initialize result must NOT have a content array (not wrapped)")
                .isFalse();
    }

    @Test
    void malformedContentLengthFrameProducesParseError() throws Exception {
        // Given: a frame with Content-Length: 100 but only a short body (deliberate mismatch).
        //
        // SCOPE NOTE: The current serve() implementation exits the loop on FrameException
        // (writes one error response and returns 0). This means the server terminates after
        // a malformed frame rather than continuing to accept subsequent frames.
        // The "server continues" half of the contract (sending a second valid request and
        // verifying it succeeds) is therefore NOT verified here — it would require the
        // loop-continues fix to be in scope.
        //
        // This test verifies the OBSERVABLE half: the malformed frame produces error code -32700.
        // The loop-continues behavior is tracked as a follow-up item in REVIEW-FINDINGS.md.
        //
        // Content-Length 100 with actual body of only {"jsonrpc":"2.0"} (18 bytes)
        // → serve() will block on readNBytes(100) and read the full 18 bytes then EOF
        // → body.length (18) != contentLength (100) → FrameException "incomplete frame body"
        String malformedFrame = "Content-Length: 100\r\n\r\n{\"jsonrpc\":\"2.0\"}";

        ProcessResult result = invokeWithStdin(malformedFrame, "serve");

        // Then: a parsed JSON-RPC error with exact code -32700 is returned.
        // Per REVIEW-5 §7 CRITICAL: substring matches on raw stdout are insufficient;
        // we must parse the framed response and assert the integer code field.
        String stdout = result.stdout();
        // Strip Content-Length framing if present, else treat as JSON-line.
        String body = stdout;
        int headerEnd = stdout.indexOf("\r\n\r\n");
        if (headerEnd >= 0) {
            body = stdout.substring(headerEnd + 4);
        }
        JsonNode response = JSON.readTree(body.strip());
        assertThat(response.path("error").path("code").asInt())
                .as("malformed Content-Length frame must produce JSON-RPC error code -32700")
                .isEqualTo(-32700);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static String jsonLine(String json) {
        return json.strip() + "\n";
    }

    private static List<JsonNode> jsonLineResponses(String stdout) throws Exception {
        List<JsonNode> responses = new ArrayList<>();
        for (String line : stdout.split("\\R")) {
            if (!line.isBlank()) {
                responses.add(JSON.readTree(line));
            }
        }
        return responses;
    }

    private static ProcessResult invokeWithStdin(String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home")).resolve("bin/java").toString());
        command.add("-XX:+PerfDisableSharedMem");
        command.add("-jar");
        command.add(distributionJar().toString());
        command.addAll(List.of(args));

        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(repoRoot().toFile());
        // Feature 177: this contract exercises manage_project_index (an Advanced-tier tool), so the serve
        // subprocess must register the full surface. ER_MCP_TOOL_TIER is the startup tier selector.
        builder.environment().put("ER_MCP_TOOL_TIER", "advanced");
        Process process = builder.start();
        process.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().close();
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        return new ProcessResult(process.waitFor(), stdout, stderr);
    }

    private static Path distributionJar() throws IOException {
        Path target = repoRoot().resolve("retrieval-distribution/target");
        try (var jars = Files.list(target)) {
            return jars.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.matches("retrieval-distribution-.+\\.jar")
                                && !name.endsWith("-sources.jar")
                                && !name.endsWith("-javadoc.jar");
                    })
                    .sorted()
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Distribution jar not found in " + target));
        }
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }

    private static void deleteRecursively(Path path) throws Exception {
        if (!java.nio.file.Files.exists(path)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = java.nio.file.Files.walk(path)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    java.nio.file.Files.deleteIfExists(p);
                } catch (java.io.IOException ignored) {
                    // best-effort cleanup
                }
            });
        }
    }

    private record ProcessResult(int exitCode, String stdout, String stderr) {
    }
}
