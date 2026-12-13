package io.effective.retrieval.core.api.model;

public record Generation(
        String artifactGenerationId,
        String graphGenerationId,
        String freshness,
        String profileHash,
        String pluginSetHash
) {
}
