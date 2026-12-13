package io.effective.retrieval.cluster.core;

/**
 * Feature 159 — per-index profile overrides carried from {@code IndexingCoordinator} to the
 * clustering step. Null override fields mean "keep the step's base config value"; only
 * {@code dropUnclusteredOrphans} is always a resolved boolean (existing 081 semantics, default true).
 *
 * <p>The {@link #applyTo(ClusteringConfig)} helper is the SINGLE place that folds these overrides
 * onto a base {@link ClusteringConfig} via its {@code with*} copiers, so the step has exactly one
 * code path and base-config ownership stays in the step.
 */
public record ClusteringRuntimeOverrides(
        String algorithm,
        Double gamma,
        Integer leidenMaxIterations,
        Long leidenSeed,
        boolean dropUnclusteredOrphans) {

    /**
     * Convenience for the existing boolean-only path: keep every Leiden setting at the base config
     * (all-null), apply only the resolved {@code dropUnclusteredOrphans}.
     */
    public static ClusteringRuntimeOverrides dropOrphansOnly(boolean dropUnclusteredOrphans) {
        return new ClusteringRuntimeOverrides(null, null, null, null, dropUnclusteredOrphans);
    }

    /** Folds the non-null override fields (and the resolved orphan-drop flag) onto {@code base}. */
    public ClusteringConfig applyTo(ClusteringConfig base) {
        ClusteringConfig effective = base.withDropUnclusteredOrphans(dropUnclusteredOrphans);
        if (algorithm != null) {
            effective = effective.withAlgorithm(algorithm);
        }
        if (gamma != null) {
            effective = effective.withGamma(gamma);
        }
        if (leidenMaxIterations != null) {
            effective = effective.withLeidenMaxIterations(leidenMaxIterations);
        }
        if (leidenSeed != null) {
            effective = effective.withLeidenSeed(leidenSeed);
        }
        return effective;
    }
}
