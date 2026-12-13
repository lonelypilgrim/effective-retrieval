package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;

/**
 * Feature 166 — ONE hazard ("must not change") on a subject artifact. A namespaced {@code code}, a human
 * {@code reason}, a {@code confidence} band projected from the supporting facts, a derived {@link Severity},
 * and a sorted/capped {@code evidence} list.
 *
 * <p><b>Severity rule (FR-003)</b>: {@code severity == DO_NOT} iff EVERY evidence row's {@code confidence} ∈
 * {EXACT, MANUAL}; if ANY row is INFERRED/HEURISTIC the constraint is {@code ADVISORY} (the weakest link
 * governs; MANUAL weight == EXACT, R10). Severity and confidence are DISTINCT fields (FR-016) — a DO_NOT is
 * never derived from non-certain evidence.
 *
 * @param code                  namespaced rule code (open string; {@link NegativeConstraintCodes})
 * @param severity              {@code DO_NOT} | {@code ADVISORY} (derived per FR-003)
 * @param reason                human, non-empty explanation
 * @param confidence            the band of the supporting facts (EXACT/MANUAL/INFERRED/HEURISTIC)
 * @param evidence              supporting facts, sorted by {@link ConstraintEvidence#ORDER}, capped at 10
 * @param evidenceTruncated     true when evidence rows were omitted by the per-constraint cap
 * @param evidenceOmittedCount  omitted evidence rows for THIS constraint (R7/I4)
 */
public record NegativeConstraint(
        String code,
        Severity severity,
        String reason,
        Confidence confidence,
        List<ConstraintEvidence> evidence,
        boolean evidenceTruncated,
        int evidenceOmittedCount
) {

    public NegativeConstraint {
        code = required(code, "code");
        reason = required(reason, "reason");
        if (severity == null) {
            throw new IllegalArgumentException("severity is required");
        }
        if (confidence == null) {
            throw new IllegalArgumentException("confidence is required");
        }
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        // FR-003/FR-016: DO_NOT is permitted ONLY when the constraint's (weakest-link) confidence band is a
        // CERTAIN band (EXACT/MANUAL). The read model derives the weakest band across every supporting fact
        // and downgrades to ADVISORY when any fact is INFERRED/HEURISTIC; this is the defensive invariant.
        if (severity == Severity.DO_NOT && !isCertain(confidence)) {
            throw new IllegalArgumentException(
                    "DO_NOT requires a certain (EXACT/MANUAL) confidence band (FR-003): " + code);
        }
        if (evidenceOmittedCount < 0) {
            throw new IllegalArgumentException("evidenceOmittedCount must be >= 0");
        }
        if (evidenceTruncated != (evidenceOmittedCount > 0)) {
            throw new IllegalArgumentException(
                    "evidenceTruncated must equal (evidenceOmittedCount > 0): " + code);
        }
    }

    /** The constraint's PRIMARY evidence: the first row after the {@link ConstraintEvidence#ORDER} sort (R4). */
    public ConstraintEvidence primaryEvidence() {
        return evidence.isEmpty() ? null : evidence.get(0);
    }

    /** The full sorted evidence-id tuple used as the final constraint-ordering tie-break (R4/FR-012). */
    public List<String> evidenceIdTuple() {
        return evidence.stream().map(ConstraintEvidence::id).toList();
    }

    /** A certain band (weight 1.0): {@code EXACT} or {@code MANUAL} (R10). */
    public static boolean isCertain(Confidence confidence) {
        return confidence == Confidence.EXACT || confidence == Confidence.MANUAL;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
