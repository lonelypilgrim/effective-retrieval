package io.effective.retrieval.core.runtime.trace;

/**
 * Feature 169 — the outcome of applying a {@link MethodFilter} to one candidate.
 *
 * @param matched  whether the candidate survives the filter
 * @param allVerbs whether the match was via an empty (all-verbs) httpMethods set
 */
record MatchVerdict(boolean matched, boolean allVerbs) {
}
