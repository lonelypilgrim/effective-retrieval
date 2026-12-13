package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.QueryGraphTool;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 204 — deep payload-shape, determinism, and schema-conformance coverage for the {@code query_graph}
 * MCP tool. Asserts the EXACT compact node/bucket/diagnostic map shapes, byte-identical determinism of the
 * serialized payload across repeat calls, and that the served schema declares the closed input vocabulary +
 * the bounded output shape (the contract a client validates against).
 */
class QueryGraphPayloadShapeTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String A1 = "java.method:com.acme.Alpha#a1()";

    @Test
    void nodePayloadCarriesExactlyTheFiveEvidenceFieldsPerNode(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "from", A1, "edgeTypes", List.of("calls"), "direction", "outgoing", "maxDepth", 8));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) payload.get("nodes");
        Map<String, Object> first = nodes.get(0);
        assertThat(first.keySet()).containsExactly("artifactId", "kind", "module", "depth", "sourceLocation");
        assertThat(first.get("artifactId")).isEqualTo("java.method:com.acme.Alpha#a2()");
        assertThat(first.get("kind")).isEqualTo("java.method");
        assertThat(first.get("module")).isEqualTo("root");
        assertThat(first.get("depth")).isEqualTo(1);
        assertThat(String.valueOf(first.get("sourceLocation"))).contains("Alpha.java");
    }

    @Test
    void truncationDiagnosticPayloadCarriesCodeSeverityMessageAndDetails(@TempDir Path root)
            throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "from", A1, "edgeTypes", List.of("calls"), "maxDepth", 8, "limit", 2));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        Map<String, Object> truncated = diagnostics.stream()
                .filter(d -> GraphQueryDiagnosticCodes.TRUNCATED.equals(d.get("code")))
                .findFirst().orElseThrow();
        assertThat(truncated.get("severity")).isEqualTo("WARN");
        assertThat(String.valueOf(truncated.get("message"))).contains("limit");
        @SuppressWarnings("unchecked")
        Map<String, Object> details = (Map<String, Object>) truncated.get("details");
        assertThat(details).containsEntry("bound", "limit").containsEntry("omittedCount", 2);
    }

    @Test
    void clampDiagnosticPayloadIsInfoWithParameterDetails(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "from", A1, "edgeTypes", List.of("calls"), "maxDepth", 1000));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        Map<String, Object> clamp = diagnostics.stream()
                .filter(d -> GraphQueryDiagnosticCodes.CLAMPED.equals(d.get("code")))
                .findFirst().orElseThrow();
        assertThat(clamp.get("severity")).isEqualTo("INFO");
        @SuppressWarnings("unchecked")
        Map<String, Object> details = (Map<String, Object>) clamp.get("details");
        assertThat(details).containsEntry("parameter", "maxDepth").containsEntry("ceiling", 8)
                .containsEntry("requested", 1000);
    }

    @Test
    void rejectionEnvelopeIsInsertionOrderedErrorCodeMessageTool(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of("from", A1, "edgeTypes", List.of("invokes")));
        assertThat(payload.keySet()).containsExactly("error", "code", "message", "tool");
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo(GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE);
        assertThat(payload.get("tool")).isEqualTo("query_graph");
    }

    @Test
    void serializedNodePayloadIsByteIdenticalAcrossRepeatCalls(@TempDir Path root) throws Exception {
        QueryGraphTool tool = tool(root);
        Map<String, Object> args = orderedArgs();
        String first = JSON.writeValueAsString(tool.handle(args));
        String second = JSON.writeValueAsString(tool.handle(args));
        assertThat(first).isEqualTo(second);
    }

    @Test
    void serializedBucketPayloadIsByteIdenticalAcrossRepeatCalls(@TempDir Path root) throws Exception {
        QueryGraphTool tool = tool(root);
        Map<String, Object> args = Map.of("groupBy", "kind");
        String first = JSON.writeValueAsString(tool.handle(args));
        String second = JSON.writeValueAsString(tool.handle(args));
        assertThat(first).isEqualTo(second);
    }

    @Test
    void servedSchemaDeclaresClosedInputVocabularyAndBoundedOutput() throws Exception {
        String resource = new String(Thread.currentThread().getContextClassLoader()
                .getResourceAsStream("mcp/tools/query_graph.schema.json").readAllBytes(), StandardCharsets.UTF_8);
        JsonNode schema = JSON.readTree(resource);

        assertThat(schema.path("name").asText()).isEqualTo("query_graph");
        // inputSchema is a plain object with NO top-level combinator (Anthropic API requirement).
        JsonNode input = schema.path("inputSchema");
        assertThat(input.path("type").asText()).isEqualTo("object");
        for (String combinator : List.of("anyOf", "oneOf", "allOf", "enum", "not")) {
            assertThat(input.has(combinator)).as("no top-level " + combinator).isFalse();
        }
        JsonNode props = input.path("properties");
        assertThat(props.fieldNames()).toIterable().containsExactlyInAnyOrder(
                "from", "edgeTypes", "direction", "maxDepth", "where", "groupBy", "limit", "budget");
        assertThat(props.path("direction").path("enum")).extracting(JsonNode::asText)
                .containsExactly("outgoing", "incoming", "both");
        assertThat(props.path("groupBy").path("enum")).extracting(JsonNode::asText)
                .containsExactly("kind", "edge-type");

        JsonNode output = schema.path("outputSchema").path("oneOf").get(0);
        // Feature 399: `diagnostics` left `required` — it is an array Rule 1 drops when empty, and
        // a query_graph page routinely carries none. It is still DECLARED, which is what "bounded
        // output" means here; the membership assertion moved to `properties`.
        assertThat(output.path("required")).extracting(JsonNode::asText)
                .contains("freshness", "mode", "expansionCount", "truncated");
        assertThat(output.path("properties").fieldNames()).toIterable().contains("diagnostics");
        assertThat(output.path("properties").path("mode").path("enum")).extracting(JsonNode::asText)
                .containsExactly("nodes", "buckets");
        // diagnostic-summary block present (the contract's assertSchemaContainsDiagnosticSummary shape).
        assertThat(resource).contains("\"diagnosticSummaries\"", "\"sampledCount\"", "\"omittedCount\"",
                "\"totalCount\"");
    }

    // ===== helpers =====

    private static Map<String, Object> orderedArgs() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("from", A1);
        args.put("edgeTypes", List.of("calls"));
        args.put("direction", "outgoing");
        args.put("maxDepth", 8);
        return args;
    }

    private static QueryGraphTool tool(Path root) throws IOException {
        writeFixture(root);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        return new QueryGraphTool(new McpRetrievalFacade(service));
    }

    private static void writeFixture(Path root) throws IOException {
        write(root, "src/main/java/com/acme/Alpha.java", """
                package com.acme;
                public class Alpha {
                    private final int alphaField = 1;
                    private final Beta beta = new Beta();
                    public int a1() { return a2() + alphaField; }
                    public int a2() { return beta.b1(); }
                }
                """);
        write(root, "src/main/java/com/acme/Beta.java", """
                package com.acme;
                public class Beta {
                    private final Gamma gamma = new Gamma();
                    public int b1() { return b2(); }
                    public int b2() { return gamma.g1(); }
                }
                """);
        write(root, "src/main/java/com/acme/Gamma.java", """
                package com.acme;
                public class Gamma {
                    public int g1() { return 42; }
                }
                """);
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
