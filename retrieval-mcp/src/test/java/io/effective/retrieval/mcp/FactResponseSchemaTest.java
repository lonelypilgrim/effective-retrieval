package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.FactResponseBounderTest.*;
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

/** Value checks are intentionally scoped; self-tests prove each additional schema construct used. */
class FactResponseSchemaTest {
    static boolean matches(JsonNode value) {
        return matchesSchema(ServedSchemas.served().outputSchema("check_facts"), value);
    }

    static boolean matchesSchema(JsonNode root, JsonNode value) {
        return ImpactBoundedSchemaTest.matches(resolve(root, root), value);
    }

    private static JsonNode resolve(JsonNode root, JsonNode rule) {
        if (rule.isObject()) {
            if (rule.has("$ref")) {
                String ref = rule.get("$ref").asText();
                if (!ref.startsWith("#/$defs/") || root.at(ref.substring(1)).isMissingNode())
                    throw new AssertionError("Unsupported schema reference: " + ref);
                return resolve(root, root.at(ref.substring(1)));
            }
            ObjectNode out = JSON.createObjectNode();
            rule.fields().forEachRemaining(e -> out.set(e.getKey(), resolve(root, e.getValue())));
            return out;
        }
        if (rule.isArray()) {
            var out = JSON.createArrayNode();
            rule.forEach(child -> out.add(resolve(root, child)));
            return out;
        }
        return rule;
    }

    @Test
    void referencedValuesAreReallyValidated() throws Exception {
        JsonNode rule = JSON.readTree("""
                {"type":"object","properties":{"subject":{"$ref":"#/$defs/reference"}},
                 "$defs":{"reference":{"type":"object","properties":{"candidatesTotal":{"type":"integer"}}}}}
                """);
        assertThat(matchesSchema(rule, JSON.readTree("{\"subject\":{\"candidatesTotal\":1}}"))).isTrue();
        assertThat(matchesSchema(rule, JSON.readTree("{\"subject\":{\"candidatesTotal\":\"bad\"}}"))).isFalse();
    }

    @Test
    void maximumConstraintHasANegativeOracle() throws Exception {
        JsonNode number = JSON.readTree("{\"type\":\"integer\",\"maximum\":50}");
        assertThat(matchesSchema(number, json(50))).isTrue();
        assertThat(matchesSchema(number, json(51))).isFalse();
    }

    @Test
    void arrayMaximumHasANegativeOracle() throws Exception {
        JsonNode array = JSON.readTree("{\"type\":\"array\",\"maxItems\":3}");
        assertThat(matchesSchema(array, json(List.of(1, 2, 3)))).isTrue();
        assertThat(matchesSchema(array, json(List.of(1, 2, 3, 4)))).isFalse();
    }

    @Test
    void unicodeMaximumLengthHasANegativeOracle() throws Exception {
        JsonNode text = JSON.readTree("{\"type\":\"string\",\"maxLength\":2}");
        assertThat(matchesSchema(text, json("😀😀"))).isTrue();
        assertThat(matchesSchema(text, json("😀😀😀"))).isFalse();
    }

    @Test
    void emptySuccessAndExistingErrorHaveExactlyTheirOwnBranches() throws Exception {
        JsonNode empty = JSON.readTree(ResponseJson.toJson(page(0, 0)));
        JsonNode error = JSON.readTree("""
                {"status":"error","diagnostics":[{"code":"check_facts.malformed_claim","severity":"error","message":"bad"}]}
                """);
        assertThat(empty.has("results")).isFalse();
        assertThat(matches(empty)).isTrue();
        assertThat(branches(empty)).containsExactly(0);
        assertThat(matches(error)).isTrue();
        assertThat(branches(error)).containsExactly(1);
        assertSelected(empty, 0);
        assertSelected(error, 1);
    }

    @Test
    void wholeValueDefaultsStayTypedEvenWhenEveryRawRowIsEmpty() throws Exception {
        Map<String, Object> page = page(9, 0);
        Map<String, Object> repeated = rows(page).get(0);
        for (int i = 1; i < 8; i++) rows(page).set(i, new java.util.LinkedHashMap<>(repeated));
        rows(page).get(8).put("reason", "x".repeat(20_000));
        refreshRollup(page);
        ObjectNode out = (ObjectNode) served(page);
        assertThat(out.path("results").size()).isEqualTo(8);
        assertThat(out.path("results").get(0).size()).isZero();
        assertThat(matches(out)).isTrue();
        assertThat(branches(out)).containsExactly(0);
        assertPrefix(out, page);
        ObjectNode bad = out.deepCopy();
        ((ObjectNode) bad.path("resultsDefaults")).put("verdict", "wrong");
        assertThat(matches(bad)).isFalse();
        bad = out.deepCopy();
        ((ObjectNode) bad.path("resultsDefaults").path("subject")).put("candidatesTotal", "bad");
        assertThat(matches(bad)).isFalse();
        bad = out.deepCopy();
        ((ObjectNode) bad.path("resultsDefaults")).put("evidence", "bad");
        assertThat(matches(bad)).isFalse();
        bad = out.deepCopy();
        ((ObjectNode) bad.path("resultsDefaults").path("evidence").get(0)).put("structural", "bad");
        assertThat(matches(bad)).isFalse();
        bad = out.deepCopy();
        ((ObjectNode) bad.path("resultsDefaults")).set("evidence", json(List.of(Map.of("structural", true), Map.of("structural", true), Map.of("structural", true), Map.of("structural", true))));
        assertThat(matches(bad)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"status", "truncated", "diagnostics", "truncation", "caveat"})
    void refusalCannotLoseItsDisclosure(String field) throws Exception {
        ObjectNode out = refusal();
        assertThat(matches(out)).isTrue();
        assertThat(branches(out)).containsExactly(2);
        assertSelected(out, 2);
        out.remove(field);
        assertThat(matches(out)).as(field).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"results", "rollup", "nextClaimIndex", "nextCursor", "resultHandle", "false", "empty-diag", "wrong-code", "negative", "bad-rollup"})
    void refusalRejectsAmbiguousSuccessAndInvalidValues(String defect) throws Exception {
        ObjectNode out = refusal();
        switch (defect) {
            case "results" -> out.putArray("results");
            case "rollup" -> out.putObject("rollup");
            case "nextClaimIndex" -> out.put("nextClaimIndex", 0);
            case "nextCursor" -> out.put("nextCursor", "offset:1");
            case "resultHandle" -> out.put("resultHandle", "rh_bad");
            case "false" -> out.put("truncated", false);
            case "empty-diag" -> out.putArray("diagnostics");
            case "wrong-code" -> ((ObjectNode) out.path("diagnostics").get(0)).put("code", "success");
            case "negative" -> ((ObjectNode) out.path("truncation")).put("droppedResults", -1);
            case "bad-rollup" -> ((ObjectNode) out.path("evaluatedRollup")).put("refuted", "bad");
            default -> throw new AssertionError(defect);
        }
        assertThat(matches(out)).as(defect).isFalse();
    }

    @Test
    void partialCountsAndDefaultsHaveLiveTypeAndRangeChecks() throws Exception {
        ObjectNode out = (ObjectNode) served(page(30, 180));
        assertThat(matches(out)).isTrue();
        for (String field : List.of("evaluatedClaims", "returnedClaims", "nextClaimIndex", "droppedResults")) {
            ObjectNode bad = out.deepCopy();
            ((ObjectNode) bad.path("truncation")).put(field, "bad");
            assertThat(matches(bad)).as(field).isFalse();
        }
        ObjectNode bad = out.deepCopy();
        ((ObjectNode) bad.path("truncation")).put("evaluatedClaims", 51);
        assertThat(matches(bad)).isFalse();
        bad = out.deepCopy();
        bad.put("generationId", "g".repeat(129));
        assertThat(matches(bad)).isFalse();
        bad = out.deepCopy();
        ((ObjectNode) bad.path("rollup")).remove("budget-partial");
        assertThat(matches(bad)).isFalse();
    }

    static List<Integer> branches(JsonNode value) {
        JsonNode root = ServedSchemas.served().outputSchema("check_facts");
        List<Integer> result = new ArrayList<>();
        for (int i = 0; i < root.path("oneOf").size(); i++) {
            ObjectNode scoped = ((ObjectNode) root.path("oneOf").get(i)).deepCopy();
            if (root.has("$defs")) scoped.set("$defs", root.get("$defs"));
            if (matchesSchema(scoped, value)) result.add(i);
        }
        return result;
    }

    private static void assertSelected(JsonNode value, int branch) {
        Set<String> keys = new LinkedHashSet<>();
        value.fieldNames().forEachRemaining(keys::add);
        assertThat(ServedSchemas.served().selectBranch("check_facts", keys).index()).isEqualTo(branch);
    }

    private static ObjectNode refusal() throws Exception {
        Map<String, Object> input = page(2, 0);
        rows(input).get(0).put("reason", "x".repeat(20_000));
        ObjectNode out = (ObjectNode) served(input);
        assertRefusal(out, "first_row_too_large");
        return out;
    }
}
