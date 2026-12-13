package io.effective.retrieval.core.runtime.validate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One payload projection for shared byte packing, CLI JSON and MCP content. */
public final class ValidationPayload {
    private ValidationPayload() { }

    /** Maps the bounded read-model value to the JSON output payload (validate_refactoring.schema.json). */
    public static Map<String, Object> toPayload(ValidationResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.status());
        payload.put("recoveryHint", result.recoveryHint());
        payload.put("subject", subjectPayload(result.subject()));
        payload.put("changeType", result.changeType());
        payload.put("overall", result.overall() == null ? null : result.overall().name());
        payload.put("findings", findingsPayload(result.findings()));
        payload.put("findingsTruncated", result.findingsTruncated());
        payload.put("omittedCount", result.omittedCount());
        payload.put("followupHandle", result.followupHandle());
        payload.put("summary", summaryPayload(result));
        payload.put("uncheckedDomains", result.uncheckedDomains());
        payload.put("missingEvidence", result.missingEvidence());
        payload.put("note", result.note());
        payload.put("artifactGenerationId", result.artifactGenerationId());
        payload.put("graphGenerationId", result.graphGenerationId());
        if (result.delivery() != null) {
            ValidationResult.Delivery delivery = result.delivery();
            if (ValidationResult.STATUS_DELIVERY_REFUSED.equals(result.status())) {
                payload.put("knownOverall", delivery.knownOverall() == null ? null : delivery.knownOverall().name());
                payload.put("knownSummary", Map.of("byDomain", delivery.knownByDomain(), "bySeverity", delivery.knownBySeverity()));
                payload.put("missingEvidenceCount", delivery.missingEvidenceCount());
            }
            Map<String, Object> disclosure = new LinkedHashMap<>();
            disclosure.put("reason", delivery.reason());
            disclosure.put("materializedFindings", delivery.materializedFindings());
            disclosure.put("returnedFindings", delivery.returnedFindings());
            disclosure.put("byteOmittedCount", delivery.byteOmittedCount());
            disclosure.put("capOmittedCount", delivery.capOmittedCount());
            disclosure.put("scope", "Materialized findings after domain count caps, before byte packing. "
                    + "summary covers delivered findings; missingEvidence and knownSummary cover all materialized findings.");
            disclosure.put("omittedFields", delivery.omittedFields());
            payload.put("delivery", disclosure);
        }
        return payload;
    }

    private static Map<String, Object> subjectPayload(ValidationResult.Subject subject) {
        if (subject == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", subject.id());
        out.put("name", subject.name());
        out.put("qualifiedName", subject.qualifiedName());
        out.put("kind", subject.kind());
        out.put("containingTypeId", subject.containingTypeId());
        out.put("sourcePath", subject.sourcePath());
        out.put("lineStart", subject.lineStart());
        out.put("lineEnd", subject.lineEnd());
        out.put("confidence", subject.confidence());
        return out;
    }

    private static List<Map<String, Object>> findingsPayload(List<Finding> findings) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Finding f : findings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("domain", f.domain());
            m.put("severity", f.severity() == null ? null : f.severity().name());
            m.put("confidence", f.confidence());
            m.put("dependentId", f.dependentId());
            m.put("dependentKind", f.dependentKind());
            m.put("linkType", f.linkType());
            m.put("via", f.via());
            m.put("evidence", evidencePayload(f.evidence()));
            m.put("note", f.note());
            m.put("remediation", f.remediation());
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> evidencePayload(Finding.Evidence evidence) {
        if (evidence == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sourcePath", evidence.sourcePath());
        out.put("lineStart", evidence.lineStart());
        out.put("lineEnd", evidence.lineEnd());
        return out;
    }

    private static Map<String, Object> summaryPayload(ValidationResult result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("byDomain", result.byDomain());
        out.put("bySeverity", result.bySeverity());
        return out;
    }

}
