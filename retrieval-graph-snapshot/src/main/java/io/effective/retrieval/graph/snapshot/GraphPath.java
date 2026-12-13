package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Link;
import java.util.List;

public record GraphPath(
        List<String> artifactIds,
        List<Link> edges
) {
    public GraphPath {
        artifactIds = List.copyOf(artifactIds == null ? List.of() : artifactIds);
        edges = List.copyOf(edges == null ? List.of() : edges);
        if (artifactIds.isEmpty()) {
            throw new IllegalArgumentException("artifactIds is required");
        }
        if (edges.size() != artifactIds.size() - 1) {
            throw new IllegalArgumentException("edges must connect adjacent artifactIds");
        }
    }
}
