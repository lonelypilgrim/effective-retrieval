package io.effective.retrieval.core.api.model.cluster;

/**
 * One row in {@code list_clusters}'s bounded page (Feature 059). Mirrors
 * {@link ClusterIdentity} but without {@code generation} (the generation is
 * already on the surrounding {@link ClusterPacket}). NO {@code dominantModule}
 * — same rationale as {@link ClusterIdentity} (research R8).
 */
public record ClusterListItem(
        String clusterId,
        String algorithm,
        int size,
        String dominantKind,
        String primaryName
) {
}
