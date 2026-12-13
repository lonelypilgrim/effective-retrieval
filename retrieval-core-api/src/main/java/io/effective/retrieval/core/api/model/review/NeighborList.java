package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a): a bounded, ordered list of {@link Neighbor}s (callers or callees) with honest
 * truncation metadata and a section-disambiguated follow-up handle (research D5).
 *
 * @param neighbors      bounded neighbor list
 * @param truncated      true when neighbors were omitted by the cap
 * @param omittedCount   exact count of omitted neighbors
 * @param followupHandle e.g. {@code callers@after=<lastId>}; empty when nothing omitted
 */
public record NeighborList(
        List<Neighbor> neighbors,
        boolean truncated,
        int omittedCount,
        String followupHandle) {
    public NeighborList {
        neighbors = List.copyOf(neighbors == null ? List.of() : neighbors);
        followupHandle = followupHandle == null ? "" : followupHandle.trim();
    }

    /** An empty, non-truncated neighbor list. */
    public static NeighborList empty() {
        return new NeighborList(List.of(), false, 0, "");
    }
}
