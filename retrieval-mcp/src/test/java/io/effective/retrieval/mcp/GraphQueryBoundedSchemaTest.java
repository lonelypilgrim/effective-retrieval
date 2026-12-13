package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.GraphQueryResponseBounderTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GraphQueryBoundedSchemaTest {
    static boolean matches(JsonNode wire) {
        return ImpactBoundedSchemaTest.matches(ServedSchemas.served().outputSchema("query_graph"), wire);
    }

    @ParameterizedTest
    @ValueSource(strings = {"nodes", "buckets"})
    void rawDefaultsAreTypedAndIdentityIsStillRequired(String mode) throws Exception {
        Map<String, Object> input = page(mode, 10, 20);
        String identity = mode.equals("nodes") ? "artifactId" : "key";
        rows(input).get(9).put(identity, "giant" + "x".repeat(20_000));
        ObjectNode out = (ObjectNode) served(input);
        assertThat(out.path(mode).size()).isEqualTo(9);
        assertThat(out.has(mode + "Defaults")).isTrue();
        assertThat(matches(out)).isTrue();
        assertThat(branches(out)).containsExactly(0);
        assertPrefix(out, input);
        ObjectNode invalid = out.deepCopy();
        ((ObjectNode) invalid.path(mode).get(0)).remove(identity);
        assertThat(matches(invalid)).as("required row identity").isFalse();
        invalid = out.deepCopy();
        ((ObjectNode) invalid.get(mode + "Defaults")).put(mode.equals("nodes") ? "depth" : "count", "bad");
        assertThat(matches(invalid)).as("typed shared defaults").isFalse();
        invalid = out.deepCopy();
        ((ObjectNode) invalid.path(mode).get(0)).put(mode.equals("nodes") ? "depth" : "count", -1);
        assertThat(matches(invalid)).as("nonnegative row numeric field").isFalse();
    }

    @Test
    void diagnosticDefaultsAlsoValidateAndRestoreTheOriginalMessages() throws Exception {
        Map<String, Object> input = page("nodes", 10, 20);
        rows(input).get(9).put("artifactId", "x".repeat(20_000));
        List<Map<String, Object>> diagnostics = new ArrayList<>();
        for (int i = 0; i < 10; i++) diagnostics.add(Map.of("code", "producer.note", "severity", "WARN", "message", "message " + i));
        input.put("diagnostics", diagnostics);
        ObjectNode out = (ObjectNode) served(input);
        assertThat(out.has("diagnosticsDefaults")).isTrue();
        assertThat(matches(out)).isTrue();
        for (int i = 0; i < 10; i++) {
            ObjectNode restored = ((ObjectNode) out.get("diagnosticsDefaults")).deepCopy();
            restored.setAll((ObjectNode) out.path("diagnostics").get(i));
            assertThat(restored).isEqualTo(JSON.valueToTree(diagnostics.get(i)));
        }
        ((ObjectNode) out.get("diagnosticsDefaults")).put("severity", 7);
        assertThat(matches(out)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"status", "truncated", "truncation", "diagnostics"})
    void missingRefusalDisclosureFailsSchema(String key) throws Exception {
        ObjectNode out = refusal();
        assertThat(matches(out)).isTrue();
        out.remove(key);
        assertThat(matches(out)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"reason", "false", "nodes", "buckets", "cursor", "handle", "negative", "mode"})
    void invalidRefusalValuesFailSchema(String defect) throws Exception {
        ObjectNode out = refusal();
        switch (defect) {
            case "reason" -> ((ObjectNode) out.get("truncation")).put("reason", "guess");
            case "false" -> out.put("truncated", false);
            case "nodes" -> out.putArray("nodes");
            case "buckets" -> out.putArray("buckets");
            case "cursor" -> out.put("nextCursor", "offset:1");
            case "handle" -> out.put("resultHandle", "rh_x");
            case "negative" -> ((ObjectNode) out.get("truncation")).put("droppedResults", -1);
            case "mode" -> out.put("mode", "invalid");
            default -> throw new AssertionError(defect);
        }
        assertThat(matches(out)).as(defect).isFalse();
    }

    @Test
    void invalidNormalModeAndNegativeExpansionFailSchema() throws Exception {
        ObjectNode out = (ObjectNode) JSON.readTree(ResponseJson.toJson(page("nodes", 1, 0)));
        assertThat(matches(out)).isTrue();
        out.put("mode", "wrong");
        assertThat(matches(out)).isFalse();
        out.put("mode", "nodes");
        out.put("expansionCount", -1);
        assertThat(matches(out)).isFalse();
    }

    @Test
    void allBranchesClassifyWithoutClaimingAnotherEnvelope() throws Exception {
        JsonNode normal = served(page("nodes", 30, 350));
        JsonNode empty = JSON.readTree(ResponseJson.toJson(page("nodes", 0, 0)));
        JsonNode rejection = JSON.readTree("""
                {"error":"invalid_parameters","code":"graph_query.unknown_parameter","message":"bad key","tool":"query_graph"}
                """);
        ObjectNode refusal = refusal();
        refusal.put("mode", "nodes");
        List<JsonNode> values = List.of(normal, empty, rejection, refusal);
        int[] indices = {0, 0, 1, 2};
        for (int i = 0; i < values.size(); i++) {
            JsonNode value = values.get(i);
            assertThat(matches(value)).isTrue();
            assertThat(branches(value)).containsExactly(indices[i]);
            Set<String> keys = new LinkedHashSet<>();
            value.fieldNames().forEachRemaining(keys::add);
            assertThat(ServedSchemas.served().selectBranch("query_graph", keys).index()).isEqualTo(indices[i]);
        }
    }

    @Test
    void refusalRequiresAtLeastOneCorrectDiagnostic() throws Exception {
        ObjectNode out = refusal();
        out.putArray("diagnostics");
        assertThat(matches(out)).as("empty refusal disclosure").isFalse();
        out = refusal();
        ((ObjectNode) out.path("diagnostics").get(0)).put("code", "producer.note");
        assertThat(matches(out)).as("wrong refusal diagnostic").isFalse();
    }

    @Test
    void minItemsOracleRejectsEmptyAndAcceptsBoundary() throws Exception {
        JsonNode rule = JSON.readTree("{\"type\":\"array\",\"minItems\":1}");
        assertThat(ImpactBoundedSchemaTest.matches(rule, JSON.readTree("[{}]"))).isTrue();
        assertThat(ImpactBoundedSchemaTest.matches(rule, JSON.readTree("[]"))).isFalse();
    }

    @Test
    void minimumOracleRejectsNegativeAndAcceptsBoundary() throws Exception {
        JsonNode rule = JSON.readTree("{\"type\":\"integer\",\"minimum\":0}");
        assertThat(ImpactBoundedSchemaTest.matches(rule, JSON.readTree("0"))).isTrue();
        assertThat(ImpactBoundedSchemaTest.matches(rule, JSON.readTree("1"))).isTrue();
        assertThat(ImpactBoundedSchemaTest.matches(rule, JSON.readTree("-1"))).isFalse();
    }

    private static ObjectNode refusal() throws Exception {
        return (ObjectNode) JSON.readTree("""
                {"status":"query_graph.delivery_refused","truncated":true,
                 "diagnostics":[{"code":"query_graph.delivery_refused","severity":"WARN","message":"Not an empty answer."}],
                 "truncation":{"maxResponseSize":8192,"measuredOriginalSize":20000,"returnedSize":500,
                 "sizeUnit":"estimated_utf8_bytes","reason":"inconsistent_page"}}
                """);
    }

    private static List<Integer> branches(JsonNode wire) {
        List<Integer> matches = new ArrayList<>();
        JsonNode choices = ServedSchemas.served().outputSchema("query_graph").path("oneOf");
        for (int i = 0; i < choices.size(); i++) if (ImpactBoundedSchemaTest.matches(choices.get(i), wire)) matches.add(i);
        return matches;
    }
}
