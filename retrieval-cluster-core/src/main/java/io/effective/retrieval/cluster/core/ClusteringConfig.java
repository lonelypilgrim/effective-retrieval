package io.effective.retrieval.cluster.core;

public record ClusteringConfig(
    boolean enabled,
    double hubDegreeThresholdPercentile,
    double edgePruningThreshold,
    double crossStackBonus,
    int maxClusterSize,
    int minClusterSize,
    double connectivityThreshold,
    double idStabilityJaccardMin,
    boolean dropUnclusteredOrphans,
    // Feature 159 — Leiden community-detection settings (appended additively).
    String algorithm,
    double gamma,
    int leidenMaxIterations,
    long leidenSeed
) {
    /**
     * Feature 159 — default CPM resolution (γ) for Leiden, FROZEN from the OpenMRS calibration sweep
     * (T019/T020; see {@code specs/159-leiden-clustering/calibration-evidence.md}). CPM γ is NOT in
     * modularity units and is extremely sensitive (the useful band is below 0.01; a modularity-style
     * ~1.0 would shatter the graph into singletons).
     *
     * <p>γ=0.0010 lands the OpenMRS projected graph at p50=23, p90=49, largest=95 (&lt; the 200 cap),
     * 0% oversize-split firing — i.e. ≈90% of clusters within the 10–50 "natural module" target
     * (SC-004). It is a sensible, project-overridable default ({@code pluginSettings.clustering.gamma}),
     * NOT an OpenMRS-locked constant. Tests assert against this NAMED symbol, not the literal.
     */
    public static final double DEFAULT_GAMMA = 0.0010;

    private static final String DEFAULT_ALGORITHM = "leiden";
    private static final int DEFAULT_LEIDEN_MAX_ITERATIONS = 10;
    private static final long DEFAULT_LEIDEN_SEED = 42L;

    /**
     * Feature 159 — former-canonical 9-arg constructor (pre-Leiden fields). Delegates to the new
     * 13-arg canonical constructor, filling the four Leiden fields with their defaults so existing
     * 9-arg callers compile unchanged and pick up the Leiden default.
     */
    public ClusteringConfig(boolean enabled, double hubDegreeThresholdPercentile,
                            double edgePruningThreshold, double crossStackBonus,
                            int maxClusterSize, int minClusterSize,
                            double connectivityThreshold, double idStabilityJaccardMin,
                            boolean dropUnclusteredOrphans) {
        this(enabled, hubDegreeThresholdPercentile, edgePruningThreshold, crossStackBonus,
                maxClusterSize, minClusterSize, connectivityThreshold, idStabilityJaccardMin,
                dropUnclusteredOrphans, DEFAULT_ALGORITHM, DEFAULT_GAMMA,
                DEFAULT_LEIDEN_MAX_ITERATIONS, DEFAULT_LEIDEN_SEED);
    }

    /**
     * Feature 081 — back-compat 8-arg constructor (pre-{@code dropUnclusteredOrphans}). Defaults
     * {@code dropUnclusteredOrphans} to {@code true} and (feature 159) the Leiden fields to their
     * defaults.
     */
    public ClusteringConfig(boolean enabled, double hubDegreeThresholdPercentile,
                            double edgePruningThreshold, double crossStackBonus,
                            int maxClusterSize, int minClusterSize,
                            double connectivityThreshold, double idStabilityJaccardMin) {
        this(enabled, hubDegreeThresholdPercentile, edgePruningThreshold, crossStackBonus,
                maxClusterSize, minClusterSize, connectivityThreshold, idStabilityJaccardMin, true);
    }

    public static ClusteringConfig defaults() {
        return new ClusteringConfig(true, 0.98, 0.10, 0.15, 200, 3, 0.30, 0.65, true,
                DEFAULT_ALGORITHM, DEFAULT_GAMMA,
                DEFAULT_LEIDEN_MAX_ITERATIONS, DEFAULT_LEIDEN_SEED);
    }

    /**
     * Feature 081 — returns a copy with {@code dropUnclusteredOrphans} overridden.
     */
    public ClusteringConfig withDropUnclusteredOrphans(boolean value) {
        return new ClusteringConfig(enabled, hubDegreeThresholdPercentile, edgePruningThreshold,
                crossStackBonus, maxClusterSize, minClusterSize, connectivityThreshold,
                idStabilityJaccardMin, value, algorithm, gamma, leidenMaxIterations, leidenSeed);
    }

    /** Feature 159 — copy with {@code algorithm} overridden (selector value, e.g. "leiden"/"wcc"). */
    public ClusteringConfig withAlgorithm(String value) {
        return new ClusteringConfig(enabled, hubDegreeThresholdPercentile, edgePruningThreshold,
                crossStackBonus, maxClusterSize, minClusterSize, connectivityThreshold,
                idStabilityJaccardMin, dropUnclusteredOrphans, value, gamma, leidenMaxIterations,
                leidenSeed);
    }

    /** Feature 159 — copy with the CPM resolution {@code gamma} overridden. */
    public ClusteringConfig withGamma(double value) {
        return new ClusteringConfig(enabled, hubDegreeThresholdPercentile, edgePruningThreshold,
                crossStackBonus, maxClusterSize, minClusterSize, connectivityThreshold,
                idStabilityJaccardMin, dropUnclusteredOrphans, algorithm, value, leidenMaxIterations,
                leidenSeed);
    }

    /** Feature 159 — copy with the Leiden max-iterations (CWTS {@code nIterations}) overridden. */
    public ClusteringConfig withLeidenMaxIterations(int value) {
        return new ClusteringConfig(enabled, hubDegreeThresholdPercentile, edgePruningThreshold,
                crossStackBonus, maxClusterSize, minClusterSize, connectivityThreshold,
                idStabilityJaccardMin, dropUnclusteredOrphans, algorithm, gamma, value, leidenSeed);
    }

    /** Feature 159 — copy with the fixed RNG seed (determinism anchor) overridden. */
    public ClusteringConfig withLeidenSeed(long value) {
        return new ClusteringConfig(enabled, hubDegreeThresholdPercentile, edgePruningThreshold,
                crossStackBonus, maxClusterSize, minClusterSize, connectivityThreshold,
                idStabilityJaccardMin, dropUnclusteredOrphans, algorithm, gamma, leidenMaxIterations,
                value);
    }
}
