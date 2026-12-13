package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class McpEntrypointFixture {
    public static final ObjectMapper JSON = new ObjectMapper();

    private McpEntrypointFixture() {
    }

    public static McpToolGateway gateway() {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(descriptor("search_artifacts", "mcp/tools/search_artifacts.schema.json"),
                input -> Map.of(
                        "summary", "1 ranked result(s)",
                        "data", List.of(Map.of("id", "java.class:OrderService")),
                        "responseConfidence", Map.of("highest", "EXACT", "lowest", "EXACT",
                                "countsByBand", Map.of("EXACT", 1)),
                        "continuation", Map.of("cursor", "next", "hasMore", true),
                        "truncated", false));
        // Feature 176: the fixture status tool is now manage_project_index (action=inspect).
        gateway.register(descriptor("manage_project_index", "mcp/tools/manage_project_index.schema.json"),
                input -> Map.of("artifactGenerationId", "artifacts-1", "graphGenerationId", "graph-1"));
        return gateway;
    }

    public static PluginToolDescriptor descriptor(String name, String schemaRef) {
        return new PluginToolDescriptor(name, "Test descriptor for " + name, schemaRef, schemaRef,
                65_536, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    public static String frame(String json) {
        return "Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + json;
    }

    public static String line(String json) {
        return json.stripTrailing() + "\n";
    }

    public static Invocation invoke(McpToolGateway gateway, String frames) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = McpServerMain.serve(
                new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8)),
                stdout,
                new PrintStream(stderr, true, StandardCharsets.UTF_8),
                gateway);
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    /**
     * Feature 120 (G2): every {@code serve} invocation now ends with exactly one low-noise shutdown-diagnostic
     * line on STDERR naming the loop-exit cause. The historical {@code stderr().isEmpty()} invariant becomes
     * "stderr carries ONLY that single shutdown line and nothing else" — this returns the non-shutdown stderr
     * remainder so callers can still assert there is no OTHER noise.
     */
    public static String stderrWithoutShutdownDiagnostic(String stderr) {
        List<String> remainder = new ArrayList<>();
        int shutdownLines = 0;
        for (String line : stderr.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            if (line.startsWith("MCP serve loop exited (")) {
                shutdownLines++;
            } else {
                remainder.add(line);
            }
        }
        if (shutdownLines > 1) {
            throw new AssertionError("expected at most one shutdown-diagnostic line, saw " + shutdownLines
                    + ": " + stderr);
        }
        return String.join("\n", remainder);
    }

    public static List<JsonNode> responses(String stdout) throws Exception {
        // Parse using raw bytes so Content-Length (byte count) aligns with body extraction.
        // Char-offset arithmetic breaks whenever the JSON body contains multi-byte UTF-8 sequences
        // (e.g. em-dash in schema descriptions) — bytes and Java chars diverge in that case.
        byte[] raw = stdout.getBytes(StandardCharsets.UTF_8);
        List<JsonNode> responses = new ArrayList<>();
        int offset = 0;
        while (offset < raw.length) {
            // Find the \r\n\r\n separator in the byte array
            int headerEnd = -1;
            for (int i = offset; i <= raw.length - 4; i++) {
                if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') {
                    headerEnd = i;
                    break;
                }
            }
            if (headerEnd < 0) {
                throw new IllegalArgumentException("missing frame header");
            }
            String header = new String(raw, offset, headerEnd - offset, StandardCharsets.UTF_8);
            int contentLength = Integer.parseInt(header.substring("Content-Length: ".length()).trim());
            int bodyStart = headerEnd + 4;
            String body = new String(raw, bodyStart, contentLength, StandardCharsets.UTF_8);
            responses.add(JSON.readTree(body));
            offset = bodyStart + contentLength;
        }
        return responses;
    }

    public static List<JsonNode> lineResponses(String stdout) throws Exception {
        List<JsonNode> responses = new ArrayList<>();
        for (String line : stdout.split("\\R")) {
            if (!line.isBlank()) {
                responses.add(JSON.readTree(line));
            }
        }
        return responses;
    }

    public record Invocation(int exitCode, String stdout, String stderr) {
    }

    /**
     * Unwraps the MCP 2024-11-05 {@code tools/call} response envelope.
     *
     * <p>Given a parsed JSON-RPC response node, extracts {@code result.content[0].text}
     * (a JSON-serialized string) and re-parses it as a {@link JsonNode}.
     *
     * <p>Cascade-update consumers replace {@code response.path("result").path(...)} with
     * {@code McpEntrypointFixture.toolCallContent(response).path(...)}.
     *
     * @param response the full JSON-RPC response node
     * @return the parsed inner tool-result payload
     * @throws Exception if the text value is missing or not valid JSON
     */
    public static JsonNode toolCallContent(JsonNode response) throws Exception {
        String text = response.path("result")
                .path("content")
                .get(0)
                .path("text")
                .textValue();
        Objects.requireNonNull(text, "result.content[0].text is null in response: " + response);
        return JSON.readTree(text);
    }

    /**
     * Thin accessor record wrapping a status-payload {@code Map<String, Object>} returned
     * by the MCP gateway's {@code index_project} or {@code index_status} tools.
     *
     * <p>Cascade-update consumers convert direct {@code (RetrievalStatus) gateway.invoke(...)}
     * casts to {@code new StatusMap((Map<String, Object>) gateway.invoke(...))} calls,
     * then use the named accessor methods instead of field-by-field map gets.
     */
    @SuppressWarnings("unchecked")
    public record StatusMap(Map<String, Object> payload) {
        public StatusMap {
            Objects.requireNonNull(payload, "payload");
        }

        public String state() {
            return (String) payload.get("state");
        }

        public String freshness() {
            return (String) payload.get("freshness");
        }

        public String jobId() {
            return (String) payload.get("jobId");
        }

        public String artifactGenerationId() {
            return (String) payload.get("artifactGenerationId");
        }

        public String graphGenerationId() {
            return (String) payload.get("graphGenerationId");
        }

        public String startedAt() {
            Object v = payload.get("startedAt");
            return v == null ? null : String.valueOf(v);
        }

        public Object queuePosition() {
            return payload.get("queuePosition");
        }

        public List<Map<String, Object>> diagnostics() {
            Object v = payload.get("diagnostics");
            if (v instanceof List<?> list) {
                return (List<Map<String, Object>>) list;
            }
            return List.of();
        }

        public Integer diagnosticCount() {
            Object v = payload.get("diagnosticCount");
            if (v instanceof Number n) {
                return n.intValue();
            }
            return null;
        }

        public Map<String, Object> validationSummary() {
            Object v = payload.get("validationSummary");
            if (v instanceof Map<?, ?> map) {
                return (Map<String, Object>) map;
            }
            return null;
        }
    }
}
