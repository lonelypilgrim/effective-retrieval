package io.effective.retrieval.core.api.model.review;

/**
 * Feature 212 (RC1a): the resolver's verdict for one {@link ReviewTarget}.
 *
 * <p>{@link #EXACT} / {@link #INFERRED} are <em>resolved</em> (land in {@code resolvedTargets});
 * {@link #AMBIGUOUS} / {@link #UNRESOLVED} are <em>unresolved</em> (land in {@code unresolvedTargets},
 * the former carrying a candidate list). Silent disambiguation is forbidden — a multi-hit name/path is
 * always {@link #AMBIGUOUS}, never an arbitrary pick (FR-004, FR-018).
 */
public enum Resolution {
    EXACT,
    INFERRED,
    AMBIGUOUS,
    UNRESOLVED;

    /** True when this resolution produced a usable stable artifact ID. */
    public boolean isResolved() {
        return this == EXACT || this == INFERRED;
    }
}
