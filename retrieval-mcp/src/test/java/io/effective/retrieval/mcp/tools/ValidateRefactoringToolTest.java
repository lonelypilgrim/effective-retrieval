package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T037 — descriptor (id, maxResponseSize=262144, FAST, documentationRefs) + toPayload mapping +
 * the O-D description that NAMES the unchecked domains.
 */
class ValidateRefactoringToolTest {

    private final ValidateRefactoringTool tool = new ValidateRefactoringTool();

    @Test
    void descriptorIsCanonicalAndBounded() {
        PluginToolDescriptor descriptor = tool.descriptor();
        assertThat(descriptor.name()).isEqualTo("validate_refactoring");
        assertThat(descriptor.maxResponseSize()).isEqualTo(262_144);
        assertThat(descriptor.timeoutClass()).isEqualTo("FAST");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/validate_refactoring.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/validate_refactoring.schema.json");
        assertThat(descriptor.documentationRefs())
                .containsExactly("validate-refactoring", "mcp-bounded-response");
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void descriptionNamesTheUncheckedDomains() {
        String description = ValidateRefactoringTool.MANUAL; // Feature 177 (FIX 1): domains in lossless MANUAL.
        assertThat(description).contains("reflection", "spring.default-bean-naming",
                "wiring.by-type-vs-by-name", "template.property-refs", "jsp", "java.field-references");
        // CG3 (275, FR-007): the description states the precise java.caller rule — bytecode-confirmed
        // (compiler-grade EXACT) callers auto-BREAKING; INFERRED/HEURISTIC callers stay REVIEW.
        assertThat(description).contains("bytecode-confirmed", "auto-BREAKING", "INFERRED/HEURISTIC calls");
        assertThat(description).doesNotContain("never auto-BREAKING");
    }

    @Test
    void toPayloadMapsAllEnvelopeFields() {
        Finding finding = new Finding("liquibase", Severity.BREAKING, "EXACT", "liquibase.changeset:c1",
                "liquibase.changeset", "changeset.creates_table", List.of("x"),
                new Finding.Evidence("schema.xml", 5, 7), "note", "remediation");
        ValidationResult result = new ValidationResult(ValidationResult.STATUS_OK, null,
                new ValidationResult.Subject("db.table:T", "T", "T", "db.table", null, "schema.xml", 1, 1,
                        "EXACT"),
                "delete", Severity.BREAKING, List.of(finding), false, 0, null,
                Map.of("liquibase", 1), Map.of("BREAKING", 1), List.of("reflection"), List.of(), null,
                "gen-a", "gen-g");

        Map<String, Object> payload = ValidateRefactoringTool.toPayload(result);
        assertThat(payload.get("status")).isEqualTo("ok");
        assertThat(payload.get("overall")).isEqualTo("BREAKING");
        assertThat(payload.get("changeType")).isEqualTo("delete");
        assertThat(payload).containsKeys("findings", "uncheckedDomains", "missingEvidence", "summary",
                "findingsTruncated", "omittedCount", "artifactGenerationId", "graphGenerationId");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) payload.get("findings");
        assertThat(findings).singleElement().satisfies(f -> {
            assertThat(f.get("domain")).isEqualTo("liquibase");
            assertThat(f.get("severity")).isEqualTo("BREAKING");
            assertThat(f.get("dependentId")).isEqualTo("liquibase.changeset:c1");
            assertThat(f.get("remediation")).isEqualTo("remediation");
        });
    }

    @Test
    void toPayloadErrorEnvelopeHasNullOverall() {
        ValidationResult error = new ValidationResult(ValidationResult.STATUS_UNSUPPORTED_KIND,
                ValidationResult.UNSUPPORTED_KIND_HINT, null, null, null, List.of(), false, 0, null,
                Map.of(), Map.of(), List.of(), List.of(), null, null, null);
        Map<String, Object> payload = ValidateRefactoringTool.toPayload(error);
        assertThat(payload.get("status")).isEqualTo("validation.unsupported_subject_kind");
        assertThat(payload.get("overall")).isNull();
        assertThat(payload.get("recoveryHint")).isEqualTo(ValidationResult.UNSUPPORTED_KIND_HINT);
    }
}
