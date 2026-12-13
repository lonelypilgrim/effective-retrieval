package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.FactResponseSchemaTest.matchesSchema;
import static io.effective.retrieval.mcp.RelatedGenerationFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.CacheMode;
import io.effective.retrieval.mcp.madd.DeferredDeliveryEnvelope;
import io.effective.retrieval.mcp.madd.ResultStats;
import io.effective.retrieval.mcp.tools.GetToolDocsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Real packets against the exact served schema; resource-side definition grafts are forbidden. */
class RelatedGenerationSchemaTest {
    @TempDir Path root;

    @ParameterizedTest
    @CsvSource({"UNBOUND,false", "UNBOUND,true", "UNINDEXED,false", "UNINDEXED,true",
            "INDEXED,false", "INDEXED,true"})
    void packetsMatchDocumentedSchema(State state, boolean refused) throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, state)) {
            ObjectNode packet = packet(fixture, refused);
            assertThat(packet.has("generationId")).isTrue();
            assertThat(packet.get("generationId"))
                    .isEqualTo(ResponseJson.mapper().valueToTree(state == State.INDEXED ? GEN : null));
            assertThat(packet.path("snapshotId").asText())
                    .isEqualTo(state == State.INDEXED ? "index:gen-433:gen-433" : "index:null:null");
            assertThat(packet.path("freshness").asText()).isEqualTo(state == State.INDEXED ? "FRESH" : "NOT_INDEXED");
            assertThat(values(packet.path("rankedResources"), "artifactId"))
                    .containsExactlyElementsOf(state == State.INDEXED && !refused ? List.of(ID) : List.of());
            assertThat(values(packet.path("diagnostics"), "code")).containsExactlyElementsOf(refused
                    ? List.of("related.prompt_ceiling_exceeded")
                    : state == State.INDEXED ? List.of() : List.of("related.low_signal"));
            if (state == State.INDEXED && !refused)
                assertThat(values(packet.path("evidencePacket"), "id")).containsExactly("ev-1");

            JsonNode schema = schema();
            assertClosure(schema, schema);
            JsonNode proposed = proposedSchema(schema);
            assertThat(matchesSchema(proposed, packet)).isTrue();
            ObjectNode oldGeneration = proposed.deepCopy();
            NullableField.GENERATION.rule(oldGeneration).put("type", "string");
            assertThat(matchesSchema(oldGeneration, packet)).isEqualTo(state == State.INDEXED);
            assertThat(matchesSchema(schema, packet)).as("the unchanged real packet conforms: %s", packet).isTrue();
            assertThat(branches(schema, packet)).containsExactly(0);
        }
    }

    /** Exact property paths: similarly named reason fields must not share this correction. */
    enum NullableField {
        GENERATION("directPacket", "generationId", "/generationId", "string", Detail.DEFAULT),
        QUALIFIED_NAME("rankedResource", "qualifiedName", "/rankedResources/0/qualifiedName", "string", Detail.SPARSE),
        ROLE("rankedResource", "role", "/rankedResources/0/role", "string", Detail.DEFAULT),
        RANK_EVIDENCE("rankedResource", "rankEvidence", "/rankedResources/0/rankEvidence", "array", Detail.DEFAULT),
        SOURCE_PATH("evidenceRecord", "sourcePath", "/evidencePacket/0/sourcePath", "string", Detail.SPARSE),
        LINE_START("evidenceRecord", "lineStart", "/evidencePacket/0/lineStart", "integer", Detail.SPARSE),
        LINE_END("evidenceRecord", "lineEnd", "/evidencePacket/0/lineEnd", "integer", Detail.SPARSE),
        SNIPPET("evidenceRecord", "snippet", "/evidencePacket/0/snippet", "string", Detail.DEFAULT),
        OMISSION_REASON("omittedAccount", "reason", "/omitted/reason", "string", Detail.DEFAULT);

        final String definition, property, pointer, oldType;
        final Detail detail;
        NullableField(String definition, String property, String pointer, String oldType, Detail detail) {
            this.definition = definition;
            this.property = property;
            this.pointer = pointer;
            this.oldType = oldType;
            this.detail = detail;
        }
        ObjectNode rule(JsonNode schema) {
            return (ObjectNode) schema.at("/$defs/" + definition + "/properties/" + property);
        }
        ObjectNode parent(JsonNode packet) {
            return (ObjectNode) packet.at(pointer.substring(0, pointer.lastIndexOf('/')));
        }
    }

    @ParameterizedTest
    @EnumSource(NullableField.class)
    void eachActualNullHasAnIndependentSchemaCause(NullableField field) throws Exception {
        State state = field == NullableField.GENERATION ? State.UNBOUND : State.INDEXED;
        try (var fixture = new RelatedGenerationFixture(root, state, field.detail)) {
            ObjectNode packet = (ObjectNode) ResponseJson.mapper().readTree(fixture.call(Map.of(
                    "prompt", prompt(false), "seedArtifactIds", state == State.INDEXED ? List.of(ID) : List.of(),
                    "includeRankExplanation", field != NullableField.RANK_EVIDENCE)));
            if (state == State.INDEXED) {
                assertThat(values(packet.path("rankedResources"), "artifactId")).containsExactly(ID);
                assertThat(packet.path("generationId").asText()).isEqualTo(GEN);
                assertThat(packet.path("freshness").asText()).isEqualTo("FRESH");
            }
            if (field != NullableField.GENERATION) {
                // Feature 498 (ROADMAP #303) superseded 433's explicit nulls on these eight: an unavailable
                // value is now ABSENT (absent ≡ null ≡ empty). The declaration is unchanged and still admits
                // the explicit null, so a pre-498 packet carrying one keeps validating — asserted here on the
                // real packet with the null put back.
                assertThat(field.parent(packet).has(field.property)).as("498: %s is omitted", field).isFalse();
                JsonNode served = schema();
                assertThat(matchesSchema(served, packet)).as("served contract accepts the 498 %s packet", field)
                        .isTrue();
                assertThat(field.rule(served).path("type"))
                        .isEqualTo(ResponseJson.mapper().valueToTree(List.of(field.oldType, "null")));
                ObjectNode withNull = packet.deepCopy();
                field.parent(withNull).putNull(field.property);
                assertThat(matchesSchema(served, withNull)).as("a pre-498 explicit-null %s still validates", field)
                        .isTrue();
                ObjectNode oneOldType = served.deepCopy();
                field.rule(oneOldType).put("type", field.oldType);
                assertThat(matchesSchema(oneOldType, withNull)).as("only the null admits it: %s", field).isFalse();
                return;
            }
            assertThat(field.parent(packet).has(field.property)).as("explicit %s", field).isTrue();
            JsonNode actualNull = packet.at(field.pointer);
            assertThat(actualNull.isNull()).as("actual %s: %s", field, packet).isTrue();
            JsonNode served = schema();
            ObjectNode oldProperty = field.rule(served).deepCopy();
            oldProperty.put("type", field.oldType);
            assertThat(ImpactBoundedSchemaTest.matches(oldProperty, actualNull)).isFalse();
            ObjectNode proposed = proposedSchema(served);
            assertThat(matchesSchema(proposed, packet)).as("proposed contract accepts actual %s packet", field).isTrue();
            ObjectNode oneOldType = proposed.deepCopy();
            field.rule(oneOldType).put("type", field.oldType);
            assertThat(matchesSchema(oneOldType, packet)).as("only %s narrowed", field).isFalse();
            assertThat(matchesSchema(served, packet)).as("actual served contract accepts %s: %s", field, packet).isTrue();
            assertThat(served).isEqualTo(proposed);
        }
    }

    @Test
    void populatedMetadataRetainsKnownValuesAndRequestedDetails() throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, State.INDEXED, Detail.ANNOTATED)) {
            JsonNode packet = ResponseJson.mapper().readTree(fixture.call(Map.of(
                    "prompt", prompt(false), "seedArtifactIds", List.of(ID), "includeSourceSnippets", true)));
            assertThat(values(packet.path("rankedResources"), "artifactId")).containsExactly(ID);
            assertThat(packet.at("/rankedResources/0/qualifiedName").asText()).isEqualTo("com.example.OrderService");
            assertThat(packet.at("/rankedResources/0/role").asText()).isEqualTo("service");
            JsonNode explanation = packet.at("/rankedResources/0/rankEvidence");
            assertThat(explanation.isArray()).isTrue();
            assertThat(values(explanation, "feature")).containsExactly("seedMatch", "lexical", "hop");
            assertThat(packet.at("/evidencePacket/0/sourcePath").asText()).isEqualTo("src/main/java/com/example/OrderService.java");
            assertThat(packet.at("/evidencePacket/0/lineStart").intValue()).isEqualTo(1);
            assertThat(packet.at("/evidencePacket/0/lineEnd").intValue()).isEqualTo(1);
            assertThat(packet.at("/evidencePacket/0/snippet").asText()).isEqualTo("OrderService");
            assertThat(matchesSchema(schema(), packet)).isTrue();
        }
    }

    @ParameterizedTest
    @EnumSource(NullableField.class)
    void nullableFieldsKeepTheirOriginalNonNullDomains(NullableField field) throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, State.INDEXED)) {
            ObjectNode good = packet(fixture, false);
            JsonNode schema = schema();
            assertThat(matchesSchema(schema, good)).isTrue();
            List<String> invalid = switch (field.oldType) {
                case "string" -> List.of("0", "true", "[]", "{}");
                case "array" -> List.of("0", "true", "\"wrong\"", "{}", "[{\"feature\":\"x\"}]");
                case "integer" -> List.of("0", "-1", "true", "\"1\"", "[]", "{}", "1.5");
                default -> throw new AssertionError(field.oldType);
            };
            for (String value : invalid) {
                ObjectNode bad = good.deepCopy();
                field.parent(bad).set(field.property, ResponseJson.mapper().readTree(value));
                assertThat(matchesSchema(schema, bad)).as("%s rejects %s", field, value).isFalse();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(NullableField.class)
    void nullableFieldsKeepTheirRequiredOrOptionalMembership(NullableField field) throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, State.INDEXED)) {
            ObjectNode packet = packet(fixture, false);
            JsonNode schema = schema();
            assertThat(matchesSchema(schema, packet)).isTrue();
            if (!field.parent(packet).has(field.property)) {
                // 498: an absent value is put back with a valid non-null so its removal is a real test.
                field.parent(packet).set(field.property, ResponseJson.mapper().readTree(switch (field.oldType) {
                    case "string" -> "\"x\"";
                    case "integer" -> "1";
                    case "array" -> "[]";
                    default -> throw new AssertionError(field.oldType);
                }));
                assertThat(matchesSchema(schema, packet)).as("%s with a valid value", field).isTrue();
            }
            field.parent(packet).remove(field.property);
            // Feature 498 (FR-005): qualifiedName, role, sourcePath, lineStart and lineEnd left `required`
            // because real replies omit them (RelatedPacketObservedAbsentTest); only generationId stays.
            boolean optional = field != NullableField.GENERATION;
            assertThat(matchesSchema(schema, packet)).as("membership of %s", field).isEqualTo(optional);
        }
    }

    private static ObjectNode proposedSchema(JsonNode served) {
        ObjectNode proposed = served.deepCopy();
        for (NullableField field : NullableField.values())
            field.rule(proposed).set("type", ResponseJson.mapper().valueToTree(List.of(field.oldType, "null")));
        return proposed;
    }

    @Test
    void outputAndAllPublishTheSameCompleteDefinitionClosure() throws Exception {
        JsonNode schema = schema();
        assertClosure(schema, schema);
        assertThat(schema.path("$defs").size()).isEqualTo(8);
        assertThat(schema.path("oneOf").get(0).path("$ref").asText()).isEqualTo("#/$defs/directPacket");
        JsonNode generation = schema.at("/$defs/directPacket/properties/generationId");
        assertThat(generation.path("type")).isEqualTo(ResponseJson.mapper().valueToTree(List.of("string", "null")));
        assertThat(generation.path("description").asText()).contains("unavailable");
        var seam = new MaddSeamTestSupport();
        var docs = new GetToolDocsTool();
        seam.gateway.register(docs.descriptor(), docs::handle);
        JsonNode all = seam.call("get_tool_docs", Map.of("toolName", "assemble_related_context", "section", "all"));
        assertThat(all.path("output")).isEqualTo(schema);
        assertClosure(all.path("output"), all.path("output"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "number", "boolean", "array", "object", "snapshot", "evidence"})
    void malformedMetadataFailsAfterARealHealthyPositiveControl(String defect) throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, State.INDEXED)) {
            JsonNode schema = schema();
            assertClosure(schema, schema);
            ObjectNode good = packet(fixture, false);
            assertThat(values(good.path("rankedResources"), "artifactId")).containsExactly(ID);
            assertThat(matchesSchema(schema, good)).isTrue();
            ObjectNode bad = good.deepCopy();
            switch (defect) {
                case "missing" -> bad.remove("generationId");
                case "number" -> bad.put("generationId", 1);
                case "boolean" -> bad.put("generationId", false);
                case "array" -> bad.putArray("generationId");
                case "object" -> bad.putObject("generationId");
                case "snapshot" -> bad.put("snapshotId", "index:missing-segment");
                case "evidence" -> ((ObjectNode) bad.path("evidencePacket").get(0)).put("id", "ev-x");
                default -> throw new AssertionError(defect);
            }
            assertThat(matchesSchema(schema, bad)).as(defect).isFalse();
        }
    }

    @Test
    void deferredDeliveryRetainsExactlyItsCanonicalAlternative() throws Exception {
        JsonNode schema = schema();
        assertClosure(schema, schema);
        var size = new DeferredDeliveryEnvelope.SizeStats(40000, 32768, 65536, 10000, true, false, false);
        JsonNode deferred = ResponseJson.mapper().valueToTree(DeferredDeliveryEnvelope.deferred(
                "rh_433", "index:gen-433:gen-433", "assemble_related_context", "auto",
                CacheMode.PAYLOAD_NO_SOURCE, false, size, ResultStats.empty()));
        assertThat(matchesSchema(schema, deferred)).isTrue();
        assertThat(branches(schema, deferred)).containsExactly(1);
        assertThat(schema.path("oneOf").get(1)).isEqualTo(
                UnreferencedResponseSchemaTest.schema("search_artifacts").path("oneOf").get(1));
    }

    @Test
    void aDanglingReferenceIsAnExplicitMatcherError() throws Exception {
        JsonNode rule = ResponseJson.mapper().readTree("{\"$ref\":\"#/$defs/missing\"}");
        assertThatThrownBy(() -> matchesSchema(rule, ResponseJson.mapper().createObjectNode()))
                .isInstanceOf(AssertionError.class)
                .hasMessage("Unsupported schema reference: #/$defs/missing");
    }

    private static JsonNode schema() { return UnreferencedResponseSchemaTest.schema("assemble_related_context"); }

    private static ObjectNode packet(RelatedGenerationFixture fixture, boolean refused) throws Exception {
        return (ObjectNode) ResponseJson.mapper().readTree(fixture.call(prompt(refused)));
    }

    private static List<String> values(JsonNode rows, String key) {
        List<String> values = new ArrayList<>();
        rows.forEach(row -> values.add(row.path(key).asText()));
        return values;
    }

    private static void assertClosure(JsonNode root, JsonNode node) {
        if (node.has("$ref")) {
            String ref = node.get("$ref").asText();
            assertThat(ref).startsWith("#/$defs/");
            assertThat(root.at(ref.substring(1)).isMissingNode()).as("Missing served definition %s", ref).isFalse();
        }
        if (node.isContainerNode()) node.forEach(child -> assertClosure(root, child));
    }

    private static List<Integer> branches(JsonNode root, JsonNode packet) {
        List<Integer> matches = new ArrayList<>();
        for (int i = 0; i < root.path("oneOf").size(); i++) {
            ObjectNode branch = root.path("oneOf").get(i).deepCopy();
            branch.set("$defs", root.get("$defs")); // Same SERVED root; never resource-only definitions.
            if (matchesSchema(branch, packet)) matches.add(i);
        }
        return matches;
    }
}
