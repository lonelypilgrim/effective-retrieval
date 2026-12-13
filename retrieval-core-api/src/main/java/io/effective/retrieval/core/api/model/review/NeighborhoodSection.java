package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a): the neighborhood section of a {@link TargetReview} — callers, callees, and the
 * framework spine.
 *
 * @param callers incoming callers
 * @param callees outgoing callees
 * @param spine   framework-entrypoint context (bounded; may be empty)
 */
public record NeighborhoodSection(
        NeighborList callers,
        NeighborList callees,
        List<SpineRef> spine) {
    public NeighborhoodSection {
        callers = callers == null ? NeighborList.empty() : callers;
        callees = callees == null ? NeighborList.empty() : callees;
        spine = List.copyOf(spine == null ? List.of() : spine);
    }
}
