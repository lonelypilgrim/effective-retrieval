package io.effective.retrieval.core.api.contract;

public record GenerationInfo(
        String artifactGenerationId,
        String graphGenerationId,
        String freshness,
        String profileHash,
        String pluginSetHash
) {
}
