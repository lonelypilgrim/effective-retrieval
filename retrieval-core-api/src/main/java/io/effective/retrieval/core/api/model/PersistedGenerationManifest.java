package io.effective.retrieval.core.api.model;

import java.time.Instant;
import java.util.Map;

public record PersistedGenerationManifest(
        String generationId,
        String artifactIndexId,
        String graphSnapshotId,
        String schemaVersion,
        Map<String, String> pluginVersions,
        String sourceFingerprint,
        GenerationFreshnessState freshnessState,
        Instant createdAt
) {
    public PersistedGenerationManifest {
        generationId = required(generationId, "generationId");
        artifactIndexId = required(artifactIndexId, "artifactIndexId");
        graphSnapshotId = required(graphSnapshotId, "graphSnapshotId");
        schemaVersion = required(schemaVersion, "schemaVersion");
        pluginVersions = Map.copyOf(pluginVersions == null ? Map.of() : pluginVersions);
        sourceFingerprint = required(sourceFingerprint, "sourceFingerprint");
        freshnessState = java.util.Objects.requireNonNull(freshnessState, "freshnessState");
        createdAt = java.util.Objects.requireNonNull(createdAt, "createdAt");
    }

    public boolean coherentWith(String artifactGenerationId, String graphGenerationId) {
        return artifactIndexId.equals(artifactGenerationId) && graphSnapshotId.equals(graphGenerationId);
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
