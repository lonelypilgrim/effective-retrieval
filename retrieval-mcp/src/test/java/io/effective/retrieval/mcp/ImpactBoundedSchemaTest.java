package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ImpactRowCarrierTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Value-aware checks of the served schema, including deliberate invalid responses. */
class ImpactBoundedSchemaTest {
    private final JsonNode schema = ServedSchemas.served().outputSchema("impact");

    @Test
    void normalRequirementsAndDeferralArePreservedAndMinimalRefusalIsSeparate() throws Exception {
        assertThat(schema.path("oneOf").size()).isEqualTo(3);
        assertThat(schema.path("oneOf").get(0).path("required"))
                .isEqualTo(JSON.valueToTree(List.of("freshnessState")));
        // Feature 531: a page names its origin one way or the other: a single originArtifactId, or originCap (always
        // present in multi mode; an empty origins list is omitted by the serializer, like every empty list).
        assertThat(schema.path("oneOf").get(0).path("anyOf")).isEqualTo(JSON.readTree(
                "[{\"required\":[\"originArtifactId\"]},{\"required\":[\"originCap\"]}]"));
        // Feature 518: a clean method origin serves no diagnostics, so the key left branch 0's `required`.
        assertThat(schema.path("oneOf").get(1).path("required"))
                .isEqualTo(JSON.valueToTree(List.of("status", "resultHandle", "snapshotId", "meta")));
        assertThat(matches(schema, minimal())).isTrue();
        assertThat(matchingBranches(minimal())).containsExactly(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"rows", "first-item", "envelope"})
    void serializedBoundedPayloadSelectsExactlyItsDocumentedBranch(String kind) throws Exception {
        Map<String, Object> input = page(80, 0, 80, kind.equals("first-item") ? 10_000 : 500);
        input.put("uncertainty", Map.of("clean", false, "heuristicLinkCount", 8, "inferredLinkCount", 0,
                "truncated", false, "omittedCount", 0));
        if (kind.equals("envelope")) input.put("originArtifactId", "x".repeat(10_000));
        JsonNode result = wire(new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("impact", kind.equals("rows") ? 8_192 : 2_048), input));
        assertThat(matches(schema, result)).as(result.toString()).isTrue();
        assertThat(matchingBranches(result)).containsExactly(kind.equals("envelope") ? 2 : 0);
        Set<String> keys = new java.util.LinkedHashSet<>();
        result.fieldNames().forEachRemaining(keys::add);
        assertThat(ServedSchemas.served().selectBranch("impact", keys).index()).isEqualTo(kind.equals("envelope") ? 2 : 0);
        ObjectNode sabotaged = ((ObjectNode) result).deepCopy();
        if (kind.equals("envelope")) sabotaged.put("originArtifactId", ORIGIN);
        else sabotaged.remove("originArtifactId");
        assertThat(matches(schema, sabotaged)).as("the fallback must not mask a broken normal page").isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"freshnessState", "completeness", "truncation", "diagnostics", "truncated"})
    void missingRefusalDisclosuresAreRejected(String key) throws Exception {
        ObjectNode response = minimal();
        response.remove(key);
        assertThat(matches(schema, response)).as("missing " + key).isFalse();
    }

    @Test
    void wrongRefusalValuesAreRejected() throws Exception {
        ObjectNode response = minimal();
        ((ObjectNode) response.get("truncation")).put("reason", "payload_too_large");
        assertThat(matches(schema, response)).isFalse();
        response = minimal();
        ((ObjectNode) response.get("completeness")).put("state", "empty");
        assertThat(matches(schema, response)).isFalse();
        response = minimal();
        response.put("truncated", false);
        assertThat(matches(schema, response)).isFalse();
        response = minimal();
        response.put("freshnessState", 42);
        assertThat(matches(schema, response)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"fraction", "text", "negative", "overflow", "contradiction"})
    void rejectedPositionsNeverLeakInvalidTotalsIntoTheServedSchema(String defect) throws Exception {
        Map<String, Object> input = page(150, 10, 80, 500);
        input.remove("uncertainty"); // Optional whole-result field is irrelevant to this consumer test.
        Object total = switch (defect) {
            case "fraction" -> 150.5;
            case "text" -> "150";
            case "negative" -> -150;
            case "overflow" -> Long.MAX_VALUE;
            case "contradiction" -> 1;
            default -> throw new AssertionError(defect);
        };
        map(input.get("pageInfo")).put("total", total);
        JsonNode result = wire(new McpResponseTruncator().enforce(MaddSeamTestSupport.descriptor("impact", 8_192), input));
        assertThat(matches(schema, result)).as(result.toString()).isTrue();
        assertThat(matchingBranches(result)).containsExactly(0);
        assertThat(result.path("pageInfo").has("total")).isFalse();
        assertThat(result.path("pageInfo").has("cursor")).isFalse();
        assertThat(result.has("continuation")).isFalse();
        assertThat(result.path("followUpHints").get(0).path("reason").asText()).contains("cannot be resumed");
    }

    @Test
    void matcherDetectsEachConstructItReliesOn() throws Exception {
        JsonNode required = JSON.readTree("{\"type\":\"object\",\"required\":[\"a\"],\"properties\":{\"a\":{\"enum\":[\"ok\"]}}}");
        assertThat(matches(required, JSON.readTree("{\"a\":\"ok\"}"))).isTrue();
        assertThat(matches(required, JSON.readTree("{}"))).isFalse();
        assertThat(matches(required, JSON.readTree("{\"a\":\"bad\"}"))).isFalse();
        assertThat(matches(required, JSON.readTree("[]"))).isFalse();
        JsonNode union = JSON.readTree("{\"type\":[\"string\",\"null\"]}");
        assertThat(matches(union, JSON.readTree("null"))).isTrue();
        assertThat(matches(union, JSON.readTree("\"text\""))).isTrue();
        assertThat(matches(union, JSON.readTree("false"))).isFalse();
        JsonNode forbidden = JSON.readTree("{\"not\":{\"required\":[\"a\"]}}");
        assertThat(matches(forbidden, JSON.readTree("{}"))).isTrue();
        assertThat(matches(forbidden, JSON.readTree("{\"a\":false}"))).isFalse();
        JsonNode one = JSON.readTree("{\"oneOf\":[{\"const\":true},{\"type\":\"boolean\"}]}");
        assertThat(matches(one, JSON.readTree("true"))).as("two matching branches is invalid").isFalse();
        assertThat(matches(one, JSON.readTree("false"))).isTrue();
        assertThat(matches(one, JSON.readTree("0"))).isFalse();
        JsonNode items = JSON.readTree("{\"type\":\"array\",\"items\":{\"type\":\"integer\"}}");
        assertThat(matches(items, JSON.readTree("[1,2]"))).isTrue();
        assertThat(matches(items, JSON.readTree("[1,2.5]"))).isFalse();
        JsonNode nested = JSON.readTree("{\"properties\":{\"x\":{\"required\":[\"y\"]}}}");
        assertThat(matches(nested, JSON.readTree("{\"x\":{}}"))).isFalse();
        assertThat(matches(nested, JSON.readTree("{\"x\":{\"y\":1}}"))).isTrue();
    }

    @Test
    void patternChecksStringsWithoutInventingAnchorsOrRejectingNullableValues() throws Exception {
        JsonNode anchored = JSON.readTree("{\"type\":\"string\",\"pattern\":\"^ev-[0-9]+$\"}");
        assertThat(matches(anchored, JSON.readTree("\"ev-1\""))).isTrue();
        assertThat(matches(anchored, JSON.readTree("\"ev-x\""))).isFalse();
        assertThat(matches(anchored, JSON.readTree("\"prefix-ev-1\""))).isFalse();
        JsonNode unanchored = JSON.readTree("{\"pattern\":\"order\"}");
        assertThat(matches(unanchored, JSON.readTree("\"pre-order-post\""))).isTrue();
        assertThat(matches(unanchored, JSON.readTree("\"invoice\""))).isFalse();
        assertThat(matches(unanchored, JSON.readTree("7"))).isTrue();
        JsonNode nullable = JSON.readTree("{\"type\":[\"string\",\"null\"],\"pattern\":\"^g-[0-9]+$\"}");
        assertThat(matches(nullable, JSON.readTree("null"))).isTrue();
        assertThat(matches(nullable, JSON.readTree("false"))).isFalse();
        assertThat(matches(nullable, JSON.readTree("\"g-2\""))).isTrue();
        assertThat(matches(nullable, JSON.readTree("\"bad\""))).isFalse();
    }

    private List<Integer> matchingBranches(JsonNode response) {
        List<Integer> found = new ArrayList<>();
        JsonNode branches = schema.path("oneOf");
        for (int i = 0; i < branches.size(); i++) if (matches(branches.get(i), response)) found.add(i);
        return found;
    }

    private static ObjectNode minimal() throws Exception {
        return (ObjectNode) JSON.readTree("""
                {"truncated":true,"freshnessState":"CURRENT",
                 "completeness":{"state":"budget-partial","bounds":[{"name":"mcpDeliveryBytes","limit":2048,"relaxable":false}]},
                 "truncation":{"maxResponseSize":2048,"measuredOriginalSize":10000,"returnedSize":600,
                   "sizeUnit":"estimated_utf8_bytes","reason":"envelope_too_large","droppedResults":80},
                 "diagnostics":[{"code":"retrieval.response_truncated","severity":"WARN","message":"Size limit."}]}
                """);
    }

    // Deliberately scoped to constructs used above, rather than claiming full JSON Schema support.
    static boolean matches(JsonNode rule, JsonNode value) {
        JsonNode type = rule.path("type");
        if (type.isTextual() && !typeMatches(type.asText(), value)) return false;
        if (type.isArray()) {
            boolean accepted = false;
            for (JsonNode t : type) accepted |= typeMatches(t.asText(), value);
            if (!accepted) return false;
        }
        if (rule.has("minimum") && value.isNumber()
                && value.decimalValue().compareTo(rule.get("minimum").decimalValue()) < 0) return false;
        if (rule.has("maximum") && value.isNumber()
                && value.decimalValue().compareTo(rule.get("maximum").decimalValue()) > 0) return false;
        if (rule.has("minLength") && value.isTextual()
                && value.asText().codePointCount(0, value.asText().length()) < rule.get("minLength").asInt()) return false;
        if (rule.has("maxLength") && value.isTextual()
                && value.asText().codePointCount(0, value.asText().length()) > rule.get("maxLength").asInt()) return false;
        // This local subset uses Java regex; it is not a general ECMA-262 schema validator.
        if (rule.has("pattern") && value.isTextual()
                && !java.util.regex.Pattern.compile(rule.get("pattern").asText()).matcher(value.asText()).find()) return false;
        if (rule.has("const") && !rule.get("const").equals(value)) return false;
        if (rule.path("enum").isArray()) {
            boolean accepted = false;
            for (JsonNode option : rule.get("enum")) accepted |= option.equals(value);
            if (!accepted) return false;
        }
        if (value.isObject()) {
            if (rule.path("additionalProperties").isBoolean() && !rule.get("additionalProperties").asBoolean()) {
                var names = value.fieldNames();
                while (names.hasNext()) if (!rule.path("properties").has(names.next())) return false;
            }
            if (rule.path("additionalProperties").isObject()) {
                var entries = value.fields();
                while (entries.hasNext()) {
                    var entry = entries.next();
                    if (!rule.path("properties").has(entry.getKey())
                            && !matches(rule.get("additionalProperties"), entry.getValue())) return false;
                }
            }
            for (JsonNode key : rule.path("required")) if (!value.has(key.asText())) return false;
            var fields = rule.path("properties").fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (value.has(entry.getKey()) && !matches(entry.getValue(), value.get(entry.getKey()))) return false;
            }
        }
        if (value.isArray() && rule.has("minItems") && value.size() < rule.get("minItems").asInt()) return false;
        if (value.isArray() && rule.has("maxItems") && value.size() > rule.get("maxItems").asInt()) return false;
        if (value.isArray() && rule.has("contains")) {
            boolean found = false;
            for (JsonNode item : value) found |= matches(rule.get("contains"), item);
            if (!found) return false;
        }
        if (value.isArray() && rule.has("items")) {
            for (JsonNode item : value) if (!matches(rule.get("items"), item)) return false;
        }
        if (rule.has("allOf")) {
            for (JsonNode branch : rule.get("allOf")) if (!matches(branch, value)) return false;
        }
        if (rule.has("not") && matches(rule.get("not"), value)) return false;
        if (rule.has("anyOf")) {
            boolean matching = false;
            for (JsonNode branch : rule.get("anyOf")) matching |= matches(branch, value);
            if (!matching) return false;
        }
        if (rule.has("oneOf")) {
            int matching = 0;
            for (JsonNode branch : rule.get("oneOf")) if (matches(branch, value)) matching++;
            if (matching != 1) return false;
        }
        return true;
    }

    private static boolean typeMatches(String type, JsonNode value) {
        return switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "boolean" -> value.isBoolean();
            case "integer" -> value.isIntegralNumber();
            case "null" -> value.isNull();
            default -> throw new AssertionError("Unsupported schema type: " + type);
        };
    }
}
