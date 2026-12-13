package io.effective.retrieval.core.api.model;

public record DependencyLicense(
        String groupId,
        String artifactId,
        String version,
        String license,
        String scope,
        boolean approved,
        String reason
) {
}
