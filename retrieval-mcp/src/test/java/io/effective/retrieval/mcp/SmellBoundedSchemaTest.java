package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.SmellResponseBounderTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.DetectSmellsTool;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Raw wire validation and negative values, independently from key-only classification. */
class SmellBoundedSchemaTest {
    static boolean matchesWire(JsonNode wire) {
        return ImpactBoundedSchemaTest.matches(ServedSchemas.served().outputSchema("detect_smells"), wire);
    }

    @Test
    void defaultsAreDocumentedForRawWireWithoutWeakeningIdentity() throws Exception {
        Map<String, Object> input = page(10, 0, 0, 80);
        rows(input).get(9).put("explanation", "z".repeat(20_000));
        JsonNode out = served(input, Map.of(), BOUND);
        assertThat(out.path("findingsCount").asInt()).isEqualTo(9);
        assertThat(out.has("findingsDefaults")).isTrue();
        assertThat(matchesWire(out)).isTrue();
        assertThat(matchingBranches(out)).containsExactly(0);
        assertPrefix(out, input, 9);
        ObjectNode invalid = out.deepCopy();
        ((ObjectNode) invalid.path("findings").get(0)).remove("smellId");
        assertThat(matchesWire(invalid)).as("row identity remains required").isFalse();
        invalid = out.deepCopy();
        invalid.remove("scopeEcho");
        assertThat(matchesWire(invalid)).as("normal envelope requirements remain intact").isFalse();
    }

    @Test
    void nestedEvidenceDefaultsRemainTypedAndReconstructTheOriginalEvidence() throws Exception {
        Map<String, Object> input = page(10, 0, 0, 80);
        List<Map<String, Object>> evidence = new ArrayList<>();
        for (int i = 0; i < 9; i++) evidence.add(Map.of("structural", false, "path", "src/P" + i + ".java",
                "lineStart", i + 1, "lineEnd", i + 2));
        rows(input).forEach(row -> row.put("evidence", evidence));
        rows(input).get(9).put("explanation", "z".repeat(20_000));
        JsonNode out = served(input, Map.of(), BOUND);
        assertThat(matchesWire(out)).isTrue();
        JsonNode row = expanded(out).get(0);
        assertThat(row.path("evidenceDefaults").path("structural").asBoolean(true)).isFalse();
        List<JsonNode> reconstructed = new ArrayList<>();
        for (JsonNode piece : row.path("evidence")) {
            ObjectNode merged = ((ObjectNode) row.get("evidenceDefaults")).deepCopy();
            merged.setAll((ObjectNode) piece);
            reconstructed.add(merged);
        }
        assertThat((JsonNode) JSON.valueToTree(reconstructed)).isEqualTo(JSON.valueToTree(evidence));
    }

    @ParameterizedTest
    @ValueSource(strings = {"first_finding_too_large", "envelope_too_large", "inconsistent_page"})
    void refusalMatchesOnlyItsOwnBranch(String reason) throws Exception {
        ObjectNode refusal = refusal(reason);
        assertThat(matchesWire(refusal)).isTrue();
        // Feature 518: the unreachable deferral branch was removed, so the refusal is branch 1.
        assertThat(matchingBranches(refusal)).containsExactly(1);
        assertThat(ServedSchemas.served().selectBranch("detect_smells", keys(refusal)).index()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"status", "truncated", "findingsCount", "truncation", "diagnostics"})
    void missingRefusalDisclosureIsRejected(String key) throws Exception {
        ObjectNode refusal = refusal("envelope_too_large");
        refusal.remove(key);
        assertThat(matchesWire(refusal)).as("missing " + key).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"false-truncated", "status", "reason", "count", "findings", "cursor", "confidence", "handle"})
    void invalidRefusalValuesAreRejected(String defect) throws Exception {
        ObjectNode invalid = refusal("envelope_too_large");
        switch (defect) {
            case "false-truncated" -> invalid.put("truncated", false);
            case "status" -> invalid.put("status", "ok");
            case "reason" -> ((ObjectNode) invalid.get("truncation")).put("reason", "guess");
            case "count" -> invalid.put("findingsCount", 1);
            case "findings" -> invalid.putArray("findings");
            case "cursor" -> invalid.put("nextCursor", "offset:1");
            case "confidence" -> invalid.putObject("responseConfidence");
            case "handle" -> invalid.put("resultHandle", "rh_1");
            default -> throw new AssertionError(defect);
        }
        assertThat(matchesWire(invalid)).as(defect).isFalse();
    }

    @Test
    void unchangedEmptyAndNotIndexedPagesRemainClassifiedDirect() throws Exception {
        JsonNode empty = JSON.readTree(ResponseJson.toJson(page(0, 0, 0, 0)));
        JsonNode missing = JSON.readTree(ResponseJson.toJson(DetectSmellsTool.toPayload(DetectSmellsResult.notIndexed())));
        for (JsonNode normal : List.of(empty, missing)) {
            assertThat(normal.has("truncated")).isFalse();
            assertThat(ServedSchemas.served().selectBranch("detect_smells", keys(normal)).index()).isZero();
        }
    }

    @Test
    void strictMatcherRejectsUndeclaredKeysOnlyWhenSchemaForbidsThem() throws Exception {
        JsonNode rule = JSON.readTree("""
                {"type":"object","additionalProperties":false,"properties":{"x":{"type":"integer"}}}
                """);
        assertThat(ImpactBoundedSchemaTest.matches(rule, JSON.readTree("{\"x\":1}"))).isTrue();
        assertThat(ImpactBoundedSchemaTest.matches(rule, JSON.readTree("{\"x\":1,\"surprise\":2}"))).isFalse();
        assertThat(ImpactBoundedSchemaTest.matches(JSON.readTree("{\"type\":\"object\"}"),
                JSON.readTree("{\"surprise\":2}"))).isTrue();
    }

    private static ObjectNode refusal(String reason) throws Exception {
        ObjectNode out = (ObjectNode) JSON.readTree("""
                {"status":"detect_smells.delivery_refused","truncated":true,"findingsCount":0,
                 "freshness":"CURRENT","truncation":{"maxResponseSize":8192,"measuredOriginalSize":9000,
                 "returnedSize":500,"sizeUnit":"estimated_utf8_bytes","reason":"envelope_too_large"},
                 "diagnostics":[{"code":"detect_smells.delivery_refused","severity":"WARN","message":"Cannot deliver."}]}
                """);
        ((ObjectNode) out.get("truncation")).put("reason", reason);
        return out;
    }

    private static List<Integer> matchingBranches(JsonNode wire) {
        List<Integer> matching = new ArrayList<>();
        JsonNode branches = ServedSchemas.served().outputSchema("detect_smells").path("oneOf");
        for (int i = 0; i < branches.size(); i++) {
            if (ImpactBoundedSchemaTest.matches(branches.get(i), wire)) matching.add(i);
        }
        return matching;
    }

    private static Set<String> keys(JsonNode node) {
        Set<String> keys = new LinkedHashSet<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }
}
