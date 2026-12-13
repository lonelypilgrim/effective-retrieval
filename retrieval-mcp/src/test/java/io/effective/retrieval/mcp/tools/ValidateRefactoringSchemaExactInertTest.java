package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275, Phase 8 / FR-013 / SC-005, blast rows C5/G1) — must-stay-INERT: the {@code validate_refactoring}
 * output schema's finding {@code confidence} enum already includes {@code EXACT}, so a PROMOTED bytecode-confirmed
 * java.caller finding (now severity BREAKING + confidence EXACT) is schema-valid with NO schema-enum change.
 * This protects the contract surface CG3 relies on (a confirmed calls finding never produces an out-of-enum
 * confidence) and documents that the only schema text edit CG3 made was the prose description, not the enum.
 */
class ValidateRefactoringSchemaExactInertTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void findingConfidenceEnumIncludesExactAndSeverityIncludesBreaking() throws Exception {
        JsonNode schema = loadSchema();
        JsonNode confidenceEnum = schema.at(
                "/outputSchema/$defs/finding/properties/confidence/enum");
        assertThat(confidenceEnum.isArray()).isTrue();
        assertThat(enumValues(confidenceEnum)).contains("EXACT", "INFERRED", "HEURISTIC", "MANUAL");

        JsonNode severityEnum = schema.at(
                "/outputSchema/$defs/finding/properties/severity/enum");
        assertThat(enumValues(severityEnum)).contains("BREAKING", "REVIEW", "SAFE");

        // The CG3 prose edit landed: the OLD overstatement is gone, the precise rule is present.
        String description = schema.get("description").asText();
        assertThat(description).doesNotContain("never auto-BREAKING");
        assertThat(description).contains("bytecode-confirmed", "auto-BREAKING");
    }

    private static java.util.List<String> enumValues(JsonNode arrayNode) {
        java.util.List<String> out = new java.util.ArrayList<>();
        arrayNode.forEach(n -> {
            if (!n.isNull()) {
                out.add(n.asText());
            }
        });
        return out;
    }

    private static JsonNode loadSchema() throws Exception {
        try (InputStream in = ValidateRefactoringSchemaExactInertTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/validate_refactoring.schema.json")) {
            assertThat(in).as("validate_refactoring schema resource must exist").isNotNull();
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
