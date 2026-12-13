package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.RefactoringResponseServedTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.mcp.tools.ValidateRefactoringTool;
import java.util.Map;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RefactoringResponseSchemaTest {
    @TempDir Path root;

    static boolean matches(JsonNode value) {
        return FactResponseSchemaTest.matchesSchema(wireOutputSchema(), value);
    }

    @Test
    void aRealLongDependentSignatureHasAnHonestOutputSchema() throws Exception {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "java.method", "src/C.java"));
        String parameters = String.join(",", java.util.Collections.nCopies(200, "java.util.concurrent.atomic.AtomicInteger"));
        for (int i = 0; i < 51; i++) {
            String id = "java.method:pkg.D" + i + "#m(" + parameters + ")";
            assertThat(id.length()).isGreaterThan(4096);
            assertThat(bytes(id)).isLessThan(32_766);
            artifacts.add(artifact(id, "java.method", "src/D" + i + ".java"));
            links.add(call("call:" + i, id, "src/D" + i + ".java", true));
        }
        try (Fixture fixture = persist(root, artifacts, links)) {
            JsonNode out = JSON.readTree(fixture.text());
            assertThat(out.path("overall").asText()).isEqualTo("BREAKING");
            assertThat(out.path("followupHandle").asText().length()).isGreaterThan(4096);
            assertThat(matches(out)).as("all raw fields, including long count-cap locator and dependent IDs").isTrue();
        }
    }
    @Test
    void schemaValuedAdditionalPropertiesHasIndependentPositiveAndNegativeOracles() throws Exception {
        JsonNode rule = JSON.readTree("""
                {"type":"object","properties":{"label":{"type":"string"}},
                 "additionalProperties":{"type":"integer","minimum":0}}
                """);
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"label\":\"ok\",\"calls\":1}"))).isTrue();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"calls\":\"1\"}"))).isFalse();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"calls\":-1}"))).isFalse();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"label\":1}"))).isFalse();
    }

    @Test
    void anyOfAcceptsOneOrSeveralMatchingAlternativesButRejectsNone() throws Exception {
        JsonNode rule = JSON.readTree("{\"anyOf\":[{\"type\":\"integer\"},{\"const\":1}]}");
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.valueToTree(1))).isTrue();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.valueToTree(2))).isTrue();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.valueToTree("neither"))).isFalse();
    }

    @Test
    void minimumStringLengthIsEnforcedInUnicodeCodePoints() throws Exception {
        JsonNode rule = JSON.readTree("{\"type\":\"string\",\"minLength\":2}");
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.valueToTree("😀a"))).isTrue();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.valueToTree("😀"))).isFalse();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.valueToTree(""))).isFalse();
    }

    @Test
    void realSuccessErrorsAndRefusalSelectExactlyTheirOwnBranch() throws Exception {
        try (Fixture fixture = callers(root.resolve("normal"), 1, 0, "src/D.java", true)) {
            JsonNode normal = JSON.readTree(fixture.text());
            assertThat(branches(normal)).containsExactly(0);
            for (Map<String, Object> args : List.of(Map.<String, Object>of("artifactId", SUBJECT, "changeType", "move"),
                    Map.<String, Object>of("artifactId", "java.method:Absent#m()", "changeType", "delete"))) {
                JsonNode error = fixture.seam().call("validate_refactoring", args);
                assertThat(error.has("uncheckedDomains")).isFalse();
                assertThat(branches(error)).containsExactly(1);
            }
        }
        ValidateRefactoringTool unbound = new ValidateRefactoringTool(new McpRetrievalFacade(new RetrievalService()));
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.gateway.register(unbound.descriptor(), unbound::handle);
        JsonNode error = seam.call("validate_refactoring", Map.of("artifactId", SUBJECT, "changeType", "delete"));
        assertThat(error.path("status").asText()).isEqualTo("validate_refactoring.not_indexed");
        assertThat(branches(error)).containsExactly(1);
        assertThat(branches(refusal())).containsExactly(2);
    }

    @Test
    void refusalCannotCarrySafeSuccessFieldsHandlesOrMissingDisclosure() throws Exception {
        ObjectNode valid = refusal();
        assertThat(matches(valid)).isTrue();
        for (String field : List.of("overall", "findings", "findingsDefaults", "summary", "followupHandle", "resultHandle", "nextCursor")) {
            ObjectNode bad = valid.deepCopy(); bad.putNull(field);
            assertThat(matches(bad)).as("forbidden refusal field %s", field).isFalse();
        }
        ObjectNode safe = valid.deepCopy(); safe.put("knownOverall", "SAFE");
        assertThat(matches(safe)).isFalse();
        for (String field : List.of("recoveryHint", "knownOverall", "knownSummary", "missingEvidenceCount", "delivery", "uncheckedDomains", "omittedCount", "findingsTruncated")) {
            ObjectNode bad = valid.deepCopy(); bad.remove(field);
            assertThat(matches(bad)).as("required refusal field %s", field).isFalse();
        }
        for (String field : List.of("reason", "materializedFindings", "returnedFindings", "byteOmittedCount", "capOmittedCount", "scope")) {
            ObjectNode bad = valid.deepCopy(); ((ObjectNode) bad.path("delivery")).remove(field);
            assertThat(matches(bad)).as("required disclosure %s", field).isFalse();
        }
    }

    @Test
    void countTypesRangesAndRefusalReturnedCountAreEnforced() throws Exception {
        ObjectNode valid = refusal();
        assertThat(matches(valid)).isTrue();
        for (String field : List.of("materializedFindings", "returnedFindings", "byteOmittedCount", "capOmittedCount")) {
            ObjectNode negative = valid.deepCopy(); ((ObjectNode) negative.path("delivery")).put(field, -1);
            assertThat(matches(negative)).as(field).isFalse();
            ObjectNode text = valid.deepCopy(); ((ObjectNode) text.path("delivery")).put(field, "1");
            assertThat(matches(text)).as(field + " type").isFalse();
        }
        ObjectNode returned = valid.deepCopy(); ((ObjectNode) returned.path("delivery")).put("returnedFindings", 1);
        assertThat(matches(returned)).isFalse();
        ObjectNode negativeMissing = valid.deepCopy(); negativeMissing.put("missingEvidenceCount", -1);
        assertThat(matches(negativeMissing)).isFalse();
        ObjectNode badDomainCount = valid.deepCopy(); ((ObjectNode) badDomainCount.path("knownSummary").path("byDomain")).put("java.caller", "one");
        assertThat(matches(badDomainCount)).isFalse();
        ObjectNode badSeverityCount = valid.deepCopy(); ((ObjectNode) badSeverityCount.path("knownSummary").path("bySeverity")).put("BREAKING", -1);
        assertThat(matches(badSeverityCount)).isFalse();
    }

    @Test
    void zeroMaterializedRefusalOmitsKnownOverallAndKeepsZeroKnowledge() throws Exception {
        ObjectNode zero = refusal();
        zero.remove("knownOverall"); zero.put("omittedCount", 0);
        ObjectNode delivery = (ObjectNode) zero.path("delivery");
        delivery.put("materializedFindings", 0); delivery.put("byteOmittedCount", 0); delivery.put("reason", "envelope_too_large");
        ((ObjectNode) zero.path("knownSummary")).remove("byDomain");
        ObjectNode counts = (ObjectNode) zero.path("knownSummary").path("bySeverity");
        counts.put("SAFE", 0); counts.put("REVIEW", 0); counts.put("BREAKING", 0);
        assertThat(matches(zero)).isTrue();
        zero.put("knownOverall", "BREAKING");
        assertThat(matches(zero)).isFalse();
    }

    @Test
    void wholeViaAndEvidenceDefaultsAndEmptyRawRowsRemainTyped() throws Exception {
        Finding finding = new Finding("spring.injection", Severity.BREAKING, "EXACT", "java.class:Dependent", "java.class",
                "injects", List.of("configured_as:spring.bean:shared"), new Finding.Evidence("src/Context.xml", 2, 8), "known", "update injection");
        var subject = new ValidationResult.Subject("java.class:Subject", "Subject", "Subject", "java.class", null, "src/Subject.java", 1, 2, "EXACT");
        // Synthetic projection fixture exercises every legal hoisted field, including whole values and identity.
        ValidationResult result = new ValidationResult("ok", null, subject, "delete", Severity.BREAKING,
                java.util.Collections.nCopies(8, finding), false, 0, null, Map.of("spring.injection", 8),
                Map.of("BREAKING", 8), List.of("reflection"), List.of(), null, "a", "g");
        ObjectNode value = (ObjectNode) JSON.readTree(ResponseJson.toJson(ValidateRefactoringTool.toPayload(result)));
        assertThat(value.path("findings")).allSatisfy(row -> assertThat(row.size()).isZero());
        assertThat(value.path("findingsDefaults").path("via").get(0).asText()).isEqualTo("configured_as:spring.bean:shared");
        assertThat(value.path("findingsDefaults").path("evidence").path("lineStart").asInt()).isEqualTo(2);
        assertThat(matches(value)).isTrue();
        ObjectNode badEvidence = value.deepCopy(); ((ObjectNode) badEvidence.path("findingsDefaults").path("evidence")).put("sourcePath", 123);
        assertThat(matches(badEvidence)).isFalse();
        ObjectNode badVia = value.deepCopy(); ((ObjectNode) badVia.path("findingsDefaults")).putArray("via").add(123);
        assertThat(matches(badVia)).isFalse();
        ObjectNode badBand = value.deepCopy(); ((ObjectNode) badBand.path("findingsDefaults")).put("severity", "LOW");
        assertThat(matches(badBand)).isFalse();
    }

    @Test
    void inputArtifactIdLengthLimitRemainsInForce() throws Exception {
        JsonNode schema = ServedSchemas.served().inputSchema("validate_refactoring");
        assertThat(FactResponseSchemaTest.matchesSchema(schema, JSON.valueToTree(Map.of("artifactId", "x".repeat(4096), "changeType", "delete")))).isTrue();
        assertThat(FactResponseSchemaTest.matchesSchema(schema, JSON.valueToTree(Map.of("artifactId", "x".repeat(4097), "changeType", "delete")))).isFalse();
    }

    private ObjectNode refusal() throws Exception {
        try (Fixture fixture = callers(root, 1, 0, "x".repeat(280_000), true)) {
            ObjectNode out = (ObjectNode) JSON.readTree(fixture.text());
            assertThat(out.path("status").asText()).isEqualTo("validate_refactoring.delivery_refused");
            return out;
        }
    }

    static ObjectNode wireOutputSchema() {
        try {
            return (ObjectNode) JSON.readTree(ResponseJson.toJson(
                    io.effective.retrieval.mcp.tools.ToolDocsService.docs("validate_refactoring", "output")));
        } catch (Exception ex) {
            throw new AssertionError("Cannot read the emitted output schema", ex);
        }
    }

    static List<Integer> branches(JsonNode value) {
        ObjectNode root = wireOutputSchema();
        List<Integer> selected = new ArrayList<>();
        for (int i = 0; i < root.path("oneOf").size(); i++) {
            ObjectNode only = root.deepCopy();
            only.putArray("oneOf").add(root.path("oneOf").get(i));
            if (FactResponseSchemaTest.matchesSchema(only, value)) selected.add(i);
        }
        return selected;
    }

}
