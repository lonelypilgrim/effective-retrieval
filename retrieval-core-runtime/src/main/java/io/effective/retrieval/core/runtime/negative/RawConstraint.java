package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;

/**
 * Feature 166 — a rule's UN-finalized constraint: the namespaced {@code code}, a human {@code reason}, a
 * {@code baseSeverity} (the rule's intended actionability before the weakest-link/downgrade derivation), and
 * the supporting facts paired with their persisted {@code confidence} bands. The
 * {@link NegativeConstraintsReadModel} folds the weakest band across {@code facts}, applies the FR-003
 * downgrade + the profile downgrade, sorts/caps evidence, and produces the final {@link NegativeConstraint}.
 *
 * <p>A {@code baseSeverity} of {@code ADVISORY} (e.g. the path-glob heuristic) is NEVER promoted to DO_NOT.
 *
 * @param code         namespaced rule code
 * @param baseSeverity the rule's intended severity (DO_NOT for a hard rule; ADVISORY for a heuristic)
 * @param reason       human, non-empty explanation
 * @param facts        the supporting facts, each paired with its persisted confidence band
 */
public record RawConstraint(
        String code,
        Severity baseSeverity,
        String reason,
        List<Fact> facts
) {

    public RawConstraint {
        facts = facts == null ? List.of() : List.copyOf(facts);
    }

    /** One supporting fact + the confidence band of the persisted artifact/link it was projected from. */
    public record Fact(ConstraintEvidence evidence, Confidence confidence) {
    }
}
