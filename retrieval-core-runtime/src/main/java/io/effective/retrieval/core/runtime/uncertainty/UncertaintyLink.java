package io.effective.retrieval.core.runtime.uncertainty;

/**
 * Feature 167 — a single {@code Confidence.HEURISTIC}-band link entry in the {@code uncertainty} block's
 * {@code heuristicLinks} list. The {@code reason} is deterministically synthesized from the link type +
 * {@code resolutionStrategy} (e.g. {@code calls/declaring-class-fallback}); never free-form per-run text.
 *
 * @param from   source artifact id (stable; enables follow-up re-fetch)
 * @param to     target artifact id
 * @param reason deterministic reason derived from link type + resolution strategy
 */
public record UncertaintyLink(String from, String to, String reason) {

    public UncertaintyLink {
        if (from == null || from.isBlank()) {
            throw new IllegalArgumentException("from is required");
        }
        if (to == null || to.isBlank()) {
            throw new IllegalArgumentException("to is required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
    }
}
