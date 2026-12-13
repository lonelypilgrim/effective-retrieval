package io.effective.retrieval.core.runtime.validate;

import java.util.List;
import java.util.Map;

/**
 * Feature 151 — the BOUNDED, deterministic, evidence-backed result envelope returned by the
 * {@code validate_refactoring} MCP tool and the {@code validate-refactoring} CLI command (both via the
 * shared {@link ValidateRefactoringService}). A pure READ model computed per call by
 * {@link ValidateRefactoringReadModel} from the active {@code GraphSnapshot}: mints NO facts, runs NO
 * resolver, calls NO LLM.
 *
 * <p><b>The deterministic SAFE rule (FR-009, gate-2 C-C):</b> {@code overall = max(finding severities)},
 * and {@code overall=SAFE} iff zero findings were materialized and the envelope is deliverable.
 * Byte loss never establishes safety: delivery refusals are non-ok even for in-process service callers. The {@link #uncheckedDomains()} list is an
 * ALWAYS-ADVISORY honesty surface (reflection, by-type wiring, absent plugins, java-field-references) — it
 * NEVER blocks, downgrades, or otherwise affects {@code overall}. Error envelopes
 * ({@code validation.unsupported_subject_kind}/{@code validation.unsupported_change_type}/
 * {@code validate_refactoring.not_indexed}) carry {@code overall=null} and are NEVER reported as SAFE.
 *
 * <p><b>Plugin-first:</b> every kind/link/domain reference is a registered namespaced STRING; this type,
 * {@link ValidateRefactoringReadModel}, {@link Finding}, and {@link ValidateRefactoringService} import NO
 * {@code io.effective.retrieval.plugin.*} package (enforced by the import-guard test).
 */
public record ValidationResult(
        String status,
        String recoveryHint,
        Subject subject,
        String changeType,
        Severity overall,
        List<Finding> findings,
        boolean findingsTruncated,
        int omittedCount,
        String followupHandle,
        Map<String, Integer> byDomain,
        Map<String, Integer> bySeverity,
        List<String> uncheckedDomains,
        List<String> missingEvidence,
        String note,
        String artifactGenerationId,
        String graphGenerationId,
        Delivery delivery
) {
    public ValidationResult {
        findings = findings == null ? List.of() : List.copyOf(findings);
        byDomain = byDomain == null ? Map.of() : Map.copyOf(byDomain);
        bySeverity = bySeverity == null ? Map.of() : Map.copyOf(bySeverity);
        uncheckedDomains = uncheckedDomains == null ? List.of() : List.copyOf(uncheckedDomains);
        missingEvidence = missingEvidence == null ? List.of() : List.copyOf(missingEvidence);
    }

    /** Existing construction form for producers whose result has not needed byte packing. */
    public ValidationResult(String status, String recoveryHint, Subject subject, String changeType,
                            Severity overall, List<Finding> findings, boolean findingsTruncated, int omittedCount,
                            String followupHandle, Map<String, Integer> byDomain, Map<String, Integer> bySeverity,
                            List<String> uncheckedDomains, List<String> missingEvidence, String note,
                            String artifactGenerationId, String graphGenerationId) {
        this(status, recoveryHint, subject, changeType, overall, findings, findingsTruncated, omittedCount,
                followupHandle, byDomain, bySeverity, uncheckedDomains, missingEvidence, note,
                artifactGenerationId, graphGenerationId, null);
    }

    /** Byte delivery accounting; known values describe the count-capped set before byte packing. */
    public record Delivery(String reason, int materializedFindings, int returnedFindings,
                           int byteOmittedCount, int capOmittedCount, Severity knownOverall,
                           Map<String, Integer> knownByDomain, Map<String, Integer> knownBySeverity,
                           int missingEvidenceCount, List<String> omittedFields) {
        public Delivery {
            knownByDomain = Map.copyOf(knownByDomain);
            knownBySeverity = Map.copyOf(knownBySeverity);
            omittedFields = List.copyOf(omittedFields);
        }
    }

    // ===== Status values + pinned recovery hints (086 STATUS_*/*_HINT precedent) =====

    /** The project is bound + indexed and the result is materialized. {@code overall=SAFE} iff zero findings. */
    public static final String STATUS_OK = "ok";

    /** Known findings or their honesty envelope could not be delivered safely within the byte limit. */
    public static final String STATUS_DELIVERY_REFUSED = "validate_refactoring.delivery_refused";

    /** The subject resolves but its kind is NOT one of the 5 v1 kinds (incl. {@code java.field}, gate-2 C-A). */
    public static final String STATUS_UNSUPPORTED_KIND = "validation.unsupported_subject_kind";

    /** The change type is unknown, OR signature-change on a non-method, OR move on a non-class/entity (Q6). */
    public static final String STATUS_UNSUPPORTED_CHANGE_TYPE = "validation.unsupported_change_type";

    /** Nothing is bound/indexed (the on-disk snapshot is absent / {@code snapshot == null}). */
    public static final String STATUS_NOT_INDEXED = "validate_refactoring.not_indexed";

    /**
     * Feature 235 (FR-003b): the project IS indexed (snapshot present) but no artifact matches the
     * requested subject id — including the loaded-but-empty index (191 I-A: an empty index is an honest
     * success, NOT not_indexed). Distinct from {@link #STATUS_NOT_INDEXED} (the true unbound case) so an
     * agent on a present index does NOT fall into the futile "run index first" loop trap.
     */
    public static final String STATUS_SUBJECT_NOT_FOUND = "validate_refactoring.subject_not_found";

    public static final String UNSUPPORTED_KIND_HINT =
            "validate_refactoring supports java.class, java.interface, java.enum, java.record, java.annotation, "
            + "java.method, spring.bean, jpa.entity, and db.table; java.field (and any other kind) is unsupported. "
            + "Pass a supported artifact id.";

    public static final String UNSUPPORTED_CHANGE_TYPE_HINT =
            "changeType must be one of rename, delete, signature-change (java.method only), or move "
            + "(Java types and jpa.entity only: java.class, java.interface, java.enum, java.record, "
            + "java.annotation, jpa.entity).";

    public static final String NOT_INDEXED_HINT =
            "No project is bound/indexed; run `index` first.";

    /**
     * Feature 235 (FR-003b): the subject-not-found hint MUST NOT instruct an unconditional re-index — the
     * project is already indexed; the subject id simply does not resolve.
     */
    public static final String SUBJECT_NOT_FOUND_HINT =
            "The project is indexed, but no artifact matches this subject id; check the id or re-index "
            + "if the code changed.";

    public boolean ok() {
        return STATUS_OK.equals(status);
    }

    /** {@code true} iff this is a SAFE OK answer (a valid answer, not an error; never an error envelope). */
    public boolean safe() {
        return ok() && overall == Severity.SAFE;
    }

    /**
     * The resolved subject (FR-004). {@code sourcePath}/{@code lineStart}/{@code lineEnd}/{@code confidence}
     * are read from the DETERMINISTIC first {@code Evidence} element ({@code Artifact} has NO
     * {@code confidence()} accessor).
     */
    public record Subject(
            String id,
            String name,
            String qualifiedName,
            String kind,
            String containingTypeId,
            String sourcePath,
            Integer lineStart,
            Integer lineEnd,
            String confidence
    ) {
    }
}
