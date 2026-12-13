package io.effective.retrieval.core.api.model.cluster;

/**
 * Compact cluster identity block for the 059 clustering-retrieval surface.
 * Surfaces only fields 056's {@code ClusterRecord} already persists; NO
 * {@code dominantModule} (research R8 — 056 does not persist per-cluster
 * module and computing at query time was explicitly rejected).
 */
public record ClusterIdentity(
        String id,
        String algorithm,
        int size,
        String dominantKind,
        String primaryName,
        String generation
) {
}
