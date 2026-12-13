package io.effective.retrieval.core.runtime.uncertainty;

/**
 * Feature 167 — a single {@code declaring-class-fallback} call entry (C3): the declaring-class receiver IS
 * resolved, but the member is unpinned among {@code candidateCount} candidates. Merges the former
 * unresolved-symbol + ambiguous-candidate notions; each link appears at most once.
 *
 * @param from           call-site (source) artifact id
 * @param to             resolved declaring-class target id
 * @param reason         deterministic, e.g. {@code member unpinned among N declaring-class candidates}
 * @param candidateCount candidate count from the link's {@code candidateCount} field; MUST be &gt; 1
 * @param invocationForm feature 343: the link's {@code invocationForm} field verbatim; null when the link
 *                       predates the mint. Projected, never synthesized.
 * @param targetResolution feature 343: the link's {@code targetResolution} field verbatim; null when the
 *                       link predates the mint. On a freshly-minted link this is always {@code may} —
 *                       unpinned is a strict SUBSET of {@code may}, not a parallel vocabulary — but it is
 *                       read off the link rather than hard-coded, so a broken mint shows up here.
 */
public record UnpinnedCall(String from, String to, String reason, int candidateCount,
        String invocationForm, String targetResolution) {

    /**
     * Feature 343: back-compat 4-arg constructor (the prior canonical signature) — both facet keys default
     * to {@code null} (unlabelled) so every existing positional call site compiles and behaves unchanged.
     */
    public UnpinnedCall(String from, String to, String reason, int candidateCount) {
        this(from, to, reason, candidateCount, null, null);
    }

    public UnpinnedCall {
        if (from == null || from.isBlank()) {
            throw new IllegalArgumentException("from is required");
        }
        if (to == null || to.isBlank()) {
            throw new IllegalArgumentException("to is required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        if (candidateCount <= 1) {
            throw new IllegalArgumentException("candidateCount must be > 1; was " + candidateCount);
        }
    }
}
