package io.effective.retrieval.core.runtime.idutil;

/**
 * Feature 230 (O2 / FR-005) — the ONE shared colon-then-hash artifact-id parse that derives the enclosing
 * class FQN from a raw artifact id of the canonical {@code <kind>:<FQN>#<member>} shape. Extracted from
 * {@code RecommendTestsReadModel.declaringFqn} so the recommend-tests read model and the coverage
 * {@code CoverageSummaryBuilder} depend on ONE implementation and cannot drift.
 *
 * <p><b>Pure + total</b>: never throws. An id without a {@code ':'} keeps the whole string; an id without a
 * {@code '#'} keeps everything after the kind prefix. A {@code null} id yields {@code null}.
 */
public final class EnclosingClassIds {

    private EnclosingClassIds() {
    }

    /**
     * Derive the enclosing-class FQN of an artifact id: strip the kind prefix (everything up to and including
     * the first {@code ':'}), then drop the member suffix (everything from the first {@code '#'}).
     *
     * @param id a raw artifact id (may be null)
     * @return the enclosing-class FQN, or {@code null} when {@code id} is null
     */
    public static String enclosingClassFqn(String id) {
        if (id == null) {
            return null;
        }
        int colon = id.indexOf(':');
        String afterKind = colon >= 0 ? id.substring(colon + 1) : id;
        int hash = afterKind.indexOf('#');
        return hash >= 0 ? afterKind.substring(0, hash) : afterKind;
    }
}
