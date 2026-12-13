package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.QueryGraphTool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 204 (T017, US3) — the {@code query_graph} MCP tool contract test. Builds a real indexed
 * {@code @TempDir} corpus, wraps the bound {@link RetrievalService} in a {@link McpRetrievalFacade}, and
 * drives {@link QueryGraphTool#handle(Map)} to assert: the success envelope (nodes + buckets modes), the
 * advanced-tier registration, EACH of the 9 rejection codes in the uniform {@code invalid_parameters}
 * envelope, the honest-zero vs loud-reject distinction, and clamp + truncation diagnostics.
 */
class QueryGraphToolContractTest {

    private static final String A1 = "java.method:com.acme.Alpha#a1()";

    // ===== success envelopes =====

    @Test
    void nodeSetModeSuccessEnvelope(@TempDir Path root) throws IOException {
        QueryGraphTool tool = tool(root);
        Map<String, Object> payload = tool.handle(Map.of(
                "from", A1, "edgeTypes", List.of("calls"), "direction", "outgoing", "maxDepth", 8));

        assertThat(payload).doesNotContainKey("error");
        assertThat(payload.get("mode")).isEqualTo("nodes");
        assertThat(payload.get("freshness")).isEqualTo("FRESH");
        assertThat(payload.get("truncated")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) payload.get("nodes");
        assertThat(nodes).extracting(n -> n.get("artifactId")).containsExactly(
                "java.method:com.acme.Alpha#a2()",
                "java.method:com.acme.Beta#b1()",
                "java.method:com.acme.Beta#b2()",
                "java.method:com.acme.Gamma#g1()");
        assertThat(nodes.get(0)).containsEntry("depth", 1).containsEntry("kind", "java.method");
        assertThat(payload.get("expansionCount")).isEqualTo(5);
    }

    @Test
    void bucketsModeSuccessEnvelope(@TempDir Path root) throws IOException {
        QueryGraphTool tool = tool(root);
        Map<String, Object> payload = tool.handle(Map.of("groupBy", "kind"));

        assertThat(payload.get("mode")).isEqualTo("buckets");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> buckets = (List<Map<String, Object>>) payload.get("buckets");
        assertThat(buckets).containsExactly(
                Map.of("key", "java.method", "count", 5L),
                Map.of("key", "java.class", "count", 3L),
                Map.of("key", "java.field", "count", 3L));
    }

    @Test
    void incomingDirectionFromG1WalksTheChainBackwards(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "from", "java.method:com.acme.Gamma#g1()", "edgeTypes", List.of("calls"),
                "direction", "incoming", "maxDepth", 8));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) payload.get("nodes");
        assertThat(nodes).extracting(n -> n.get("artifactId")).containsExactly(
                "java.method:com.acme.Beta#b2()",
                "java.method:com.acme.Beta#b1()",
                "java.method:com.acme.Alpha#a2()",
                "java.method:com.acme.Alpha#a1()");
    }

    @Test
    void edgeTypeBucketsFromScopedSuccessEnvelope(@TempDir Path root) throws IOException {
        Map<String, Object> payload = tool(root).handle(Map.of(
                "from", A1, "edgeTypes", List.of("calls"), "maxDepth", 8, "groupBy", "edge-type"));
        assertThat(payload.get("mode")).isEqualTo("buckets");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> buckets = (List<Map<String, Object>>) payload.get("buckets");
        assertThat(buckets).containsExactly(Map.of("key", "calls", "count", 4L));
    }

    @Test
    void honestZeroAggregationReportsBucketModeWithEmptyBuckets(@TempDir Path root) throws IOException {
        // groupBy set + from a leaf method via edge-type with no matching edges → empty buckets, mode=buckets.
        Map<String, Object> payload = tool(root).handle(Map.of(
                "from", "java.method:com.acme.Gamma#g1()", "edgeTypes", List.of("calls"),
                "direction", "outgoing", "groupBy", "edge-type"));
        assertThat(payload).doesNotContainKey("error");
        assertThat(payload.get("mode")).isEqualTo("buckets");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> buckets = (List<Map<String, Object>>) payload.get("buckets");
        assertThat(buckets).isEmpty();
        assertThat(codes(payload)).contains(GraphQueryDiagnosticCodes.NO_RESULTS);
    }

    @Test
    void notIndexedFacadeReturnsNotIndexedDiagnosticNotReject() {
        // A single-service facade over a bare (unbound) service → graph_query.not_indexed, NOT a reject.
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        QueryGraphTool tool = new QueryGraphTool(facade);
        Map<String, Object> payload = tool.handle(Map.of("from", A1, "edgeTypes", List.of("calls")));
        assertThat(payload).doesNotContainKey("error");
        assertThat(payload.get("freshness")).isEqualTo("NOT_INDEXED");
        assertThat(codes(payload)).contains(GraphQueryDiagnosticCodes.NOT_INDEXED);
    }

    @Test
    void nonScalarWhereValueListIsRejectedAsInvalidWhere(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", A1, "where", Map.of("kind", List.of("a", "b")))),
                GraphQueryDiagnosticCodes.INVALID_WHERE, "kind");
    }

    @Test
    void registeredOnAdvancedTierWithMcpOnlyDescriptor() {
        var descriptors = McpServerMain.gatewayForTier(true).descriptors();
        assertThat(descriptors).extracting(d -> d.name()).contains("query_graph");
        var queryGraph = descriptors.stream().filter(d -> d.name().equals("query_graph")).findFirst().orElseThrow();
        assertThat(queryGraph.maxResponseSize()).isEqualTo(65_536);
        assertThat(queryGraph.cliEquivalentStatus()).isEqualTo("MCP_ONLY");
        assertThat(queryGraph.mcpOnlyReason()).contains("No CLI equivalent");
        // Core-only tier does NOT register it.
        assertThat(McpServerMain.defaultGateway().descriptors())
                .extracting(d -> d.name()).doesNotContain("query_graph");
    }

    // ===== the 9 rejection codes (structural + service-lifted), uniform envelope =====

    @Test
    void unknownParameterRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", A1, "bogus", "x")),
                GraphQueryDiagnosticCodes.UNKNOWN_PARAMETER, "bogus");
    }

    @Test
    void invalidWhereNestedMapRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", A1, "where", Map.of("kind", Map.of("nested", "x")))),
                GraphQueryDiagnosticCodes.INVALID_WHERE, "where");
    }

    @Test
    void unsupportedWhereKeyRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", A1, "where", Map.of("name", "x"))),
                GraphQueryDiagnosticCodes.UNSUPPORTED_WHERE_KEY, "name");
    }

    @Test
    void invalidDirectionRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", A1, "direction", "sideways")),
                GraphQueryDiagnosticCodes.INVALID_DIRECTION, "sideways");
    }

    @Test
    void unsupportedGroupByClusterRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("groupBy", "cluster")),
                GraphQueryDiagnosticCodes.UNSUPPORTED_GROUP_BY, "cluster");
    }

    @Test
    void blankFromWithoutGroupByRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("edgeTypes", List.of("calls"))),
                GraphQueryDiagnosticCodes.INVALID_ARTIFACT_ID, "from");
    }

    @Test
    void absentFromArtifactRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", "java.method:com.acme.Nope#x()")),
                GraphQueryDiagnosticCodes.ARTIFACT_NOT_FOUND, "Nope");
    }

    @Test
    void undeclaredEdgeTypeRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", A1, "edgeTypes", List.of("invokes"))),
                GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE, "invokes");
    }

    @Test
    void unknownKindRejection(@TempDir Path root) throws IOException {
        assertReject(tool(root).handle(Map.of("from", A1, "where", Map.of("kind", "java.widget"))),
                GraphQueryDiagnosticCodes.UNKNOWN_KIND, "java.widget");
    }

    // ===== honest-zero vs loud-reject + clamp/truncation =====

    @Test
    void honestZeroIsSuccessNotRejection(@TempDir Path root) throws IOException {
        // declares is a VALID edge type but a method has no outgoing declares → honest zero (status ok).
        Map<String, Object> payload = tool(root).handle(Map.of(
                "from", A1, "edgeTypes", List.of("declares"), "direction", "outgoing"));
        assertThat(payload).doesNotContainKey("error");
        assertThat(payload.get("mode")).isEqualTo("nodes");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) payload.get("nodes");
        assertThat(nodes).isEmpty();
        assertThat(codes(payload)).contains(GraphQueryDiagnosticCodes.NO_RESULTS);
    }

    @Test
    void clampAndTruncationDiagnosticsAreSurfaced(@TempDir Path root) throws IOException {
        QueryGraphTool tool = tool(root);
        // maxDepth above ceiling → clamp; limit cut → truncation.
        Map<String, Object> payload = tool.handle(Map.of(
                "from", A1, "edgeTypes", List.of("calls"), "maxDepth", 1000, "limit", 2));
        assertThat(payload.get("truncated")).isEqualTo(true);
        List<String> codes = codes(payload);
        assertThat(codes).contains(GraphQueryDiagnosticCodes.CLAMPED, GraphQueryDiagnosticCodes.TRUNCATED);
    }

    // ===== helpers =====

    private static QueryGraphTool tool(Path root) throws IOException {
        writeFixture(root);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        McpRetrievalFacade facade = new McpRetrievalFacade(service);
        return new QueryGraphTool(facade);
    }

    private static void assertReject(Map<String, Object> payload, String code, String tokenSubstring) {
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo(code);
        assertThat(payload.get("tool")).isEqualTo("query_graph");
        assertThat(String.valueOf(payload.get("message"))).contains(tokenSubstring);
    }

    @SuppressWarnings("unchecked")
    private static List<String> codes(Map<String, Object> payload) {
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        return diagnostics.stream().map(d -> String.valueOf(d.get("code"))).toList();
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
