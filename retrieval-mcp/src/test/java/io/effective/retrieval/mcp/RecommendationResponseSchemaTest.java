package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.RecommendationDeliverySafetyTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RecommendationResponseSchemaTest {
    @TempDir Path root;
    static JsonNode schema(String tool) { return UnreferencedResponseSchemaTest.schema(tool); }
    static boolean matches(String tool, JsonNode out) { return FactResponseSchemaTest.matchesSchema(schema(tool), out); }

    @Test
    void allOfOracleRequiresEveryBranchAndPreservesNestedNegation() throws Exception {
        JsonNode rule = JSON.readTree("""
                {"allOf":[{"type":"object","required":["status"]},
                  {"properties":{"status":{"const":"ok"}}},
                  {"not":{"anyOf":[{"required":["meta"]},{"required":["resultHandle"]}]}}]}
                """);
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"status\":\"ok\"}"))).isTrue();
        for (String bad : List.of("{}", "[]", "{\"status\":\"wrong\"}", "{\"status\":\"ok\",\"meta\":{}}",
                "{\"status\":\"ok\",\"resultHandle\":null}"))
            assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree(bad))).as(bad).isFalse();
    }

    @Test
    void realCompactNormalDefaultsErrorsAndSharedRefusalValidateInBothSchemas() throws Exception {
        try (var f = fixture(root, 0, 0, 20)) {
            JsonNode normal = JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            assertThat(normal.has("directEvidenceTestsDefaults")).isTrue(); assertBoth(normal);
            JsonNode error = JSON.readTree(ResponseJson.toJson(f.tool().handle(query(List.of()))));
            assertThat(error.has("caveat")).isFalse(); assertBoth(error);
            Map<String, Object> gaps = query(List.of("java.method:absent#unknown()"));
            JsonNode empty = JSON.readTree(ResponseJson.toJson(f.tool().handle(gaps)));
            assertThat(empty.has("directEvidenceTests")).isFalse(); assertBoth(empty);
        }
        try (var f = fixture(root.resolve("large"), 0, 49, 50)) {
            JsonNode refusal = JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            assertRefusal(refusal, "envelope_too_large", 50, 49, 0); assertBoth(refusal);
        }
    }

    @Test
    void bytePartialAndTightReadRefusalUseTheSameStrictRecommendationFamily() throws Exception {
        try (var f = RecommendationCachedReadTest.pathFixture(root, 70, 1600)) {
            var cached = RecommendationCachedReadTest.defer(f);
            JsonNode partial = cached.seam().call("read_cached_result", Map.of("resultHandle", cached.handle()));
            assertThat(partial.path("delivery").path("reason").asText()).isEqualTo("response_too_large"); assertBoth(partial);
            JsonNode read = cached.seam().call("read_cached_result", Map.of("resultHandle", cached.handle(), "maxResponseSize", 4096));
            assertRefusal(read, "read_bound_too_small", 50, 0, 0); assertBoth(read);
            Set<String> keys = new LinkedHashSet<>(); read.fieldNames().forEachRemaining(keys::add);
            assertThat(ServedSchemas.served().selectBranch("recommend_tests", keys).index()).isZero();
            assertThat(ServedSchemas.served().selectBranch("read_cached_result", keys).index()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"directEvidenceTests", "extendedTests", "coverageGaps", "countsByTier", "totalDistinct", "followupHandle"})
    void refusalCannotAdmitAnySuccessFieldEvenNull(String field) throws Exception {
        try (var f = fixture(root, 0, 49, 50)) {
            ObjectNode good = (ObjectNode) JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            assertBoth(good); good.putNull(field);
            assertThat(matches("recommend_tests", good)).as(field).isFalse();
            assertThat(matches("read_cached_result", good)).as(field).isFalse();
        }
    }

    @Test
    void missingReasonCaveatAndMistypedCountersNeverValidate() throws Exception {
        try (var f = fixture(root, 0, 49, 50)) {
            ObjectNode good = (ObjectNode) JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids())))); assertBoth(good);
            ObjectNode noReason = good.deepCopy(); ((ObjectNode) noReason.path("delivery")).remove("reason"); assertNeither(noReason);
            ObjectNode noCaveat = good.deepCopy(); noCaveat.remove("caveat"); assertNeither(noCaveat);
            ObjectNode wrongReason = good.deepCopy(); ((ObjectNode) wrongReason.path("delivery")).put("reason", "resume_here"); assertNeither(wrongReason);
            for (JsonNode number : List.<JsonNode>of(JSON.valueToTree(-1), JSON.valueToTree(1.5), JSON.valueToTree("50"), JSON.valueToTree(4294967301L))) {
                ObjectNode bad = good.deepCopy(); ((ObjectNode) bad.path("delivery")).set("materializedTests", number); assertNeither(bad);
            }
        }
    }

    @Test
    void successCannotBorrowRefusalStatusAndDefaultsStayTyped() throws Exception {
        try (var f = fixture(root, 0, 0, 20)) {
            ObjectNode good = (ObjectNode) JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids())))); assertBoth(good);
            ObjectNode bad = good.deepCopy(); bad.put("status", "recommend_tests.delivery_refused"); assertNeither(bad);
            bad = good.deepCopy(); ((ObjectNode) bad.path("directEvidenceTestsDefaults")).put("tier", 7); assertNeither(bad);
            bad = good.deepCopy(); ((ObjectNode) bad.path("directEvidenceTests").get(0)).put("testId", 7); assertNeither(bad);
            bad = good.deepCopy(); bad.remove("caveat"); assertNeither(bad);
            bad = good.deepCopy(); bad.remove("totalDistinct"); assertNeither(bad);
        }
    }

    @Test
    void snapshotlessControlsAreRejectedByTheCommonCarrierRatherThanAdmitted() throws Exception {
        for (String raw : List.of("{\"status\":\"not_found\",\"meta\":{\"reason\":\"missing\"}}",
                "{\"status\":\"not_found\",\"meta\":{},\"resultHandle\":\"rh_missing\"}")) {
            JsonNode control = JSON.readTree(raw); Set<String> keys = new LinkedHashSet<>(); control.fieldNames().forEachRemaining(keys::add);
            assertThat(ServedSchemas.served().selectBranch("read_cached_result", keys).index()).isEqualTo(1);
            assertThat(matches("read_cached_result", control)).isFalse();
            assertThat(FactResponseSchemaTest.matchesSchema(schema("read_cached_result").path("oneOf").get(1).path("allOf").get(0), control)).isFalse();
        }
    }

    @Test
    void deferredEnvelopeCannotSelectInlineCarrierAndControlKeysRemainExcludedFromInlineValues() throws Exception {
        try (var f = fixture(root, 0, 0, 20)) {
            MaddSeamTestSupport seam = new MaddSeamTestSupport(); seam.artifactGen = GEN; seam.graphGen = GEN;
            seam.gateway.register(f.tool().descriptor(), f.tool()::handle);
            Map<String, Object> request = query(f.ids()); request.put("deliveryPolicy", "defer");
            JsonNode deferred = seam.call("recommend_tests", request);
            assertThat(deferred.path("status").asText()).isEqualTo("deferred");
            Set<String> keys = new LinkedHashSet<>(); deferred.fieldNames().forEachRemaining(keys::add);
            // This seam selects non-deferral branches only; a deferred envelope must have no candidate.
            assertThatThrownBy(() -> ServedSchemas.served().selectBranch("recommend_tests", keys))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("no eligible non-deferral branch");
            assertThat(matches("recommend_tests", deferred)).isTrue();
            ObjectNode normal = (ObjectNode) JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            assertBoth(normal);
            for (String field : List.of("snapshotId", "meta", "resultHandle")) {
                ObjectNode bad = normal.deepCopy(); bad.putNull(field); assertNeither(bad);
            }
        }
    }

    @Test
    void containsOracleChecksAnActualMatchingArrayElement() throws Exception {
        JsonNode names = JSON.readTree("{\"type\":\"array\",\"contains\":{\"const\":\"capOmittedCount\"}}");
        assertThat(FactResponseSchemaTest.matchesSchema(names, JSON.readTree("[\"else\",\"capOmittedCount\"]"))).isTrue();
        for (String raw : List.of("[]", "[\"else\"]", "[7]", "{}"))
            assertThat(FactResponseSchemaTest.matchesSchema(names, JSON.readTree(raw))).as(raw).isFalse();
        JsonNode nested = JSON.readTree("""
                {"type":"array","contains":{"type":"object","required":["count"],
                  "properties":{"count":{"type":"integer","minimum":0}}}}
                """);
        assertThat(FactResponseSchemaTest.matchesSchema(nested, JSON.readTree("[{\"else\":1},{\"count\":0}]"))).isTrue();
        for (String raw : List.of("[]", "[{\"count\":-1}]", "[{\"count\":\"0\"}]", "[{}]"))
            assertThat(FactResponseSchemaTest.matchesSchema(nested, JSON.readTree(raw))).as(raw).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"capOmittedCount", "coverageGapCount", "recallDiagnosticCount"})
    void everyUnavailableRefusalCountNeedsItsExactOmissionName(String field) throws Exception {
        try (var f = fixture(root, 0, 49, 50)) {
            ObjectNode out = (ObjectNode) JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            assertBoth(out); ObjectNode delivery = (ObjectNode) out.path("delivery");
            assertThat(delivery.has(field)).isTrue(); delivery.remove(field); assertNeither(out);
            ((com.fasterxml.jackson.databind.node.ArrayNode) delivery.path("omittedFields")).add("unrelated"); assertNeither(out);
            ((com.fasterxml.jackson.databind.node.ArrayNode) delivery.path("omittedFields")).add(field); assertBoth(out);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"producer", "read"})
    void unknownMaterializationAndReadCountsRequireEveryExactDisclosure(String kind) throws Exception {
        try (var f = fixture(root, 0, 49, 50)) {
            ObjectNode out = (ObjectNode) JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            if (kind.equals("read")) {
                var cached = RecommendationCachedReadTest.defer(f);
                out = (ObjectNode) cached.seam().call("read_cached_result", Map.of("resultHandle", cached.handle(), "maxResponseSize", 4096));
            }
            assertBoth(out); ObjectNode delivery = (ObjectNode) out.path("delivery");
            java.util.ArrayList<String> fields = new java.util.ArrayList<>(List.of("materializedTests", "byteOmittedCount", "knownCountsByTier"));
            if (kind.equals("read")) fields.addAll(List.of("canonicalReturnedTests", "canonicalByteOmittedCount", "readWithheldTests"));
            fields.forEach(delivery::remove); delivery.putArray("omittedFields"); assertNeither(out);
            delivery.withArray("omittedFields").add("unrelated"); assertNeither(out);
            for (int i = 0; i < fields.size(); i++) {
                delivery.withArray("omittedFields").add(fields.get(i));
                if (i + 1 < fields.size()) assertNeither(out); else assertBoth(out);
            }
        }
    }

    @Test
    void unavailableRadiusKnowledgeRequiresTheCompletePairedDisclosure() throws Exception {
        try (var f = fixture(root, 0, 49, 50)) {
            ObjectNode out = (ObjectNode) JSON.readTree(ResponseJson.toJson(f.tool().handle(query(f.ids()))));
            assertBoth(out); out.remove("radiusTruncated"); assertNeither(out);
            out.remove("radiusOmittedCount"); assertNeither(out);
            ObjectNode delivery = (ObjectNode) out.path("delivery");
            delivery.withArray("omittedFields").add("radiusOmittedCount"); assertNeither(out);
            delivery.withArray("omittedFields").add("radiusTruncated"); assertBoth(out);
        }
    }

    @Test
    void originatingDefinitionsAndAlternativesAreMechanicallyEmbeddedInReader() {
        JsonNode origin = schema("recommend_tests"); JsonNode reader = schema("read_cached_result");
        assertThat(origin.path("oneOf").size()).isEqualTo(2); assertThat(reader.path("oneOf").size()).isEqualTo(3); // 518: + origin branch
        assertThat(reader.path("oneOf").get(1).path("oneOf").get(1)).isEqualTo(origin.path("oneOf").get(0));
        origin.path("$defs").fields().forEachRemaining(e -> assertThat(reader.path("$defs").path(e.getKey())).as(e.getKey()).isEqualTo(e.getValue()));
        assertThat(origin.path("$defs").size()).isGreaterThan(0);
    }
    private static void assertBoth(JsonNode out) {
        assertThat(matches("recommend_tests", out)).as("origin %s", out.path("status")).isTrue();
        assertThat(matches("read_cached_result", out)).as("reader %s", out.path("status")).isTrue();
    }
    private static void assertNeither(JsonNode out) {
        assertThat(matches("recommend_tests", out)).isFalse(); assertThat(matches("read_cached_result", out)).isFalse();
    }
}
