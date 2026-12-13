package io.effective.retrieval.core.runtime.cluster;

/**
 * Bounded request for {@code cluster_for_artifact} (Feature 059). A
 * non-positive {@code maxResponseSize} is treated as "unset" and falls back
 * to the default (mirrors 058's convention).
 */
public record ClusterForArtifactRequest(
        String artifactId,
        int maxResponseSize
) {
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 32 * 1024;

    public ClusterForArtifactRequest {
        maxResponseSize = maxResponseSize > 0 ? maxResponseSize : DEFAULT_MAX_RESPONSE_SIZE;
    }

    public static ClusterForArtifactRequest of(String artifactId) {
        return new ClusterForArtifactRequest(artifactId, DEFAULT_MAX_RESPONSE_SIZE);
    }
}
