package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;

/**
 * Feature 166 — a pure rule evaluator. Keyed ENTIRELY on namespaced strings (Principle I); reads the snapshot
 * via the BOUNDED {@code artifact}/{@code linksFrom}/{@code linksTo} accessors only (FR-004/SC-009); never
 * mutates; never calls {@code linksUnboundedScan()}.
 *
 * <p>Returns ZERO or more {@link RawConstraint}s for {@code subject}; a rule that matches several bindings of
 * the same kind returns ONE {@code RawConstraint} whose {@code facts} enumerate each binding (FR-018). When a
 * required join is unavailable the rule returns nothing and MAY append a reduced-precision diagnostic to
 * {@code diagnostics} (FR-005a) — never fabricates.
 */
public interface NegativeConstraintRule {

    /** The namespaced rule code this evaluator owns (for config disable/downgrade dispatch). */
    String code();

    /** True when this rule applies to the subject's kind (cheap pre-filter before the bounded reads). */
    boolean appliesTo(Artifact subject);

    /**
     * Evaluate the rule. Bounded reads only.
     *
     * @param snapshot    the active snapshot (bounded accessors only)
     * @param subject     the resolved subject artifact
     * @param config      the loaded profile config (globs etc.)
     * @param diagnostics a sink for optional reduced-precision diagnostic messages (FR-005a)
     */
    List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                 NegativeConstraintsConfig config, List<String> diagnostics);
}
