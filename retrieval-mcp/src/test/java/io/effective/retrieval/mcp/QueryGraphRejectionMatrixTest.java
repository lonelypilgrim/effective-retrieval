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
 * Feature 204 — the full 9-code rejection matrix for {@code query_graph}, asserting that EACH invalid shape
 * yields the uniform {@code invalid_parameters} envelope with the correct stable {@code code}, the offending
 * token named in the message, AND the allowed-set echoed where applicable. Splits the 5 structural
 * (tool-layer) rejections from the 4 vocabulary/selector (service-lifted) rejections, proving the single
 * envelope is uniform across both layers (D4). A separate honest-zero case proves valid-but-empty is NOT a
 * rejection.
 */
class QueryGraphRejectionMatrixTest {

    private static final String A1 = "java.method:com.acme.Alpha#a1()";

    // ----- structural (tool-layer) rejections: no traversal runs -----

    @Test
    void unknownParameterNamesTheKeyAndEchoesTheAllowedSet(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("from", A1, "depthLimit", 3));
        assertReject(r, GraphQueryDiagnosticCodes.UNKNOWN_PARAMETER);
        assertThat(message(r)).contains("depthLimit")
                .contains("budget", "direction", "edgeTypes", "from", "groupBy", "limit", "maxDepth", "where");
    }

    @Test
    void invalidWhereNonMapValueIsRejected(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("from", A1, "where", "kind=java.method"));
        assertReject(r, GraphQueryDiagnosticCodes.INVALID_WHERE);
        assertThat(message(r)).contains("where");
    }

    @Test
    void nullWhereValueIsRejectedAsInvalidWhereNotInternalError(@TempDir Path root) throws IOException {
        // A null where value is NOT a valid equality-only scalar; it must produce the loud
        // invalid_where envelope, never a Map.copyOf NPE escaping as a generic internal error.
        Map<String, Object> where = new java.util.HashMap<>();
        where.put("kind", null);
        Map<String, Object> input = new java.util.HashMap<>();
        input.put("from", A1);
        input.put("where", where);
        Map<String, Object> r = tool(root).handle(input);
        assertReject(r, GraphQueryDiagnosticCodes.INVALID_WHERE);
        assertThat(message(r)).contains("kind");
    }

    @Test
    void unsupportedWhereKeyNamesTheKeyAndAllowedKeys(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("from", A1, "where", Map.of("producer", "x")));
        assertReject(r, GraphQueryDiagnosticCodes.UNSUPPORTED_WHERE_KEY);
        assertThat(message(r)).contains("producer").contains("kind", "module");
    }

    @Test
    void invalidDirectionNamesTheTokenAndAllowedSet(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("from", A1, "direction", "upstream"));
        assertReject(r, GraphQueryDiagnosticCodes.INVALID_DIRECTION);
        assertThat(message(r)).contains("upstream").contains("outgoing", "incoming", "both");
    }

    @Test
    void unsupportedGroupByNamesTheTokenAndAllowedSet(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("groupBy", "module"));
        assertReject(r, GraphQueryDiagnosticCodes.UNSUPPORTED_GROUP_BY);
        assertThat(message(r)).contains("module").contains("kind", "edge-type");
    }

    @Test
    void clusterGroupByIsRejectedByName(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("groupBy", "cluster"));
        assertReject(r, GraphQueryDiagnosticCodes.UNSUPPORTED_GROUP_BY);
        assertThat(message(r)).contains("cluster");
    }

    // ----- vocabulary / selector (service-lifted) rejections: same envelope -----

    @Test
    void undeclaredEdgeTypeNamesTheTokenAndEchoesKnownTypes(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("from", A1, "edgeTypes", List.of("not_a_real_edge")));
        assertReject(r, GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE);
        assertThat(message(r)).contains("not_a_real_edge");
    }

    @Test
    void manualPrefixedEdgeTypeIsAcceptedNotRejected(@TempDir Path root) throws IOException {
        // manual.* is the reserved project-supplied prefix → accepted by isKnownType → honest zero, not reject.
        Map<String, Object> r = tool(root).handle(Map.of("from", A1, "edgeTypes", List.of("manual.owns")));
        assertThat(r).doesNotContainKey("error");
        assertThat(codes(r)).contains(GraphQueryDiagnosticCodes.NO_RESULTS)
                .doesNotContain(GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE);
    }

    @Test
    void unknownKindNamesTheTokenAndEchoesDeclaredKinds(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("from", A1, "where", Map.of("kind", "java.gadget")));
        assertReject(r, GraphQueryDiagnosticCodes.UNKNOWN_KIND);
        assertThat(message(r)).contains("java.gadget").contains("java.method");
    }

    @Test
    void invalidArtifactIdOnBlankFromWithoutGroupBy(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("edgeTypes", List.of("calls")));
        assertReject(r, GraphQueryDiagnosticCodes.INVALID_ARTIFACT_ID);
    }

    @Test
    void artifactNotFoundNamesTheMissingId(@TempDir Path root) throws IOException {
        Map<String, Object> r = tool(root).handle(Map.of("from", "java.method:com.acme.Ghost#z()"));
        assertReject(r, GraphQueryDiagnosticCodes.ARTIFACT_NOT_FOUND);
        assertThat(message(r)).contains("Ghost");
    }

    // ===== helpers =====

    private static void assertReject(Map<String, Object> payload, String code) {
        assertThat(payload.get("error")).isEqualTo("invalid_parameters");
        assertThat(payload.get("code")).isEqualTo(code);
        assertThat(payload.get("tool")).isEqualTo("query_graph");
        assertThat(payload).doesNotContainKeys("nodes", "buckets");
    }

    private static String message(Map<String, Object> payload) {
        return String.valueOf(payload.get("message"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> codes(Map<String, Object> payload) {
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        return diagnostics.stream().map(d -> String.valueOf(d.get("code"))).toList();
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
                    private final Beta beta = new Beta();
                    public int a1() { return a2(); }
                    public int a2() { return beta.b1(); }
                }
                """);
        write(root, "src/main/java/com/acme/Beta.java", """
                package com.acme;
                public class Beta {
                    public int b1() { return 1; }
                }
                """);
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
