package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 — {@link ValidateRefactoringTool#toPayload} edge mapping: a null subject (error envelope) maps
 * to a null subject payload; a finding with null evidence maps to a null evidence object; the via list, the
 * truncation scalars, the summary maps, and the missingEvidence list are carried verbatim; the not-indexed
 * envelope keeps its recoveryHint and a null overall.
 */
class ValidateRefactoringToolPayloadEdgeTest {

    @Test
    void nullSubjectAndNullEvidenceMapToNullPayloadEntries() {
        Finding noEvidence = new Finding("java.caller", Severity.REVIEW, "INFERRED",
                "java.method:org.x.A#a()", "java.method", "calls", List.of(), null, "n", "r");
        ValidationResult result = new ValidationResult(ValidationResult.STATUS_OK, null, null, "delete",
                Severity.REVIEW, List.of(noEvidence), false, 0, null, Map.of("java.caller", 1),
                Map.of("REVIEW", 1), List.of(), List.of("java.method:org.x.A#a()"), null, "g", "g");

        Map<String, Object> payload = ValidateRefactoringTool.toPayload(result);
        assertThat(payload.get("subject")).isNull();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) payload.get("findings");
        assertThat(findings.get(0).get("evidence")).isNull();
        assertThat(findings.get(0).get("via")).isEqualTo(List.of());
        assertThat(payload.get("missingEvidence")).isEqualTo(List.of("java.method:org.x.A#a()"));
    }

    @Test
    void truncationScalarsAndSummaryMapsAreCarried() {
        ValidationResult result = new ValidationResult(ValidationResult.STATUS_OK, null, null,
                "signature-change", Severity.REVIEW, List.of(), true, 383, "java.caller@after=z",
                Map.of("java.caller", 50), Map.of("REVIEW", 50), List.of("reflection"), List.of(), "a note",
                "g", "g");
        Map<String, Object> payload = ValidateRefactoringTool.toPayload(result);
        assertThat(payload.get("findingsTruncated")).isEqualTo(true);
        assertThat(payload.get("omittedCount")).isEqualTo(383);
        assertThat(payload.get("followupHandle")).isEqualTo("java.caller@after=z");
        assertThat(payload.get("note")).isEqualTo("a note");
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) payload.get("summary");
        assertThat(summary.get("byDomain")).isEqualTo(Map.of("java.caller", 50));
        assertThat(summary.get("bySeverity")).isEqualTo(Map.of("REVIEW", 50));
    }

    @Test
    void notIndexedEnvelopeKeepsRecoveryHintAndNullOverall() {
        ValidationResult result = new ValidationResult(ValidationResult.STATUS_NOT_INDEXED,
                ValidationResult.NOT_INDEXED_HINT, null, null, null, List.of(), false, 0, null, Map.of(),
                Map.of(), List.of(), List.of(), null, null, null);
        Map<String, Object> payload = ValidateRefactoringTool.toPayload(result);
        assertThat(payload.get("status")).isEqualTo("validate_refactoring.not_indexed");
        assertThat(payload.get("recoveryHint")).isEqualTo(ValidationResult.NOT_INDEXED_HINT);
        assertThat(payload.get("overall")).isNull();
        assertThat(payload.get("findings")).isEqualTo(List.of());
    }
}
