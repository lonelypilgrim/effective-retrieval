package io.effective.retrieval.core.runtime.trace;

/**
 * Feature 169 — the outcome of matching a query URL against one candidate {@code urlPatterns} entry.
 *
 * @param matchedPattern   the pattern that matched
 * @param specificityRank  0 == most specific; literal &gt; {var} &gt; * (FR-003); a higher rank is
 *                         less specific
 * @param specificityReason human-readable per-segment explanation
 */
public record TraceUrlMatch(String matchedPattern, int specificityRank, String specificityReason) {
}
