package io.effective.retrieval.core.api.model;

public enum GenerationFreshnessState {
    CURRENT,
    NOT_INDEXED,
    STALE,
    PARTIAL,
    INCOMPATIBLE,
    /**
     * Feature 345 (FR-024/FR-031, research D15): the generation is bound and readable but a coverage
     * violation (FR-014/FR-015) or a marker-present/census-missing failure (FR-037) means it must not
     * call itself fresh. It is an INDEXED state — a result carrying real hops cannot honestly label
     * itself un-indexed, which is the trap feature 337 had to fix for {@link #PARTIAL}.
     *
     * <p>{@code FAILED} is deliberately NOT added here: it keeps falling through to
     * {@link #NOT_INDEXED} in {@code impactFreshness}, unchanged by this feature.
     */
    INVALID
}
