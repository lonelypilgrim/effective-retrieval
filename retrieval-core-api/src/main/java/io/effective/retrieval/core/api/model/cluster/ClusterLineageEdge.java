package io.effective.retrieval.core.api.model.cluster;

/**
 * One cluster-to-cluster lineage edge surfaced by {@code describe_cluster}
 * (Feature 059, research R7). 056 persists only a flat
 * {@code neighborClusterIds: List<String>} per {@code ClusterRecord} with NO
 * direction, per-edge weight, contributing-link-type counts, or per-edge
 * evidence — so v1 surfaces only what is honestly available:
 * the neighbor id and (when resolvable in this snapshot) the neighbor's
 * compact identity block. Missing neighbors are recorded with null
 * {@code neighborSummary}, not dropped.
 */
public record ClusterLineageEdge(
        String neighborClusterId,
        ClusterIdentity neighborSummary
) {
}
