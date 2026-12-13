package io.effective.retrieval.core.api.model.cluster;

/** Compact {kind, count} pair used in {@link ClusterSummary#dominantKinds()}. */
public record KindCount(String kind, int count) {
}
