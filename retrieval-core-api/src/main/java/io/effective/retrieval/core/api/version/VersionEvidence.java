package io.effective.retrieval.core.api.version;

import io.effective.retrieval.core.api.model.Confidence;

/**
 * Feature 122 (FR-001): one framework-agnostic version-evidence row. Carries NO framework enums —
 * the framework hint, coordinate, version and band markers are opaque strings supplied by a plugin
 * or the core POM pre-pass. {@code axis} defaults to {@code "runtime"} when null.
 *
 * <p>Optional fields ({@code frameworkHint}, {@code coordinate}, {@code exactVersion},
 * {@code inferredRange}) are nullable; {@code sourceType}, {@code marker}, {@code sourcePath},
 * {@code scope} and {@code confidence} are required.
 */
public record VersionEvidence(
        EvidenceSource sourceType,
        String frameworkHint,
        String axis,
        String coordinate,
        String exactVersion,
        String inferredRange,
        String marker,
        String sourcePath,
        VersionScope scope,
        Confidence confidence
) {
    public enum EvidenceSource {
        PROFILE,
        BUILD,
        XML,
        SOURCE,
        FILENAME
    }

    public VersionEvidence {
        if (sourceType == null) {
            throw new IllegalArgumentException("sourceType is required");
        }
        axis = axis == null || axis.isBlank() ? "runtime" : axis.trim();
        if (marker == null || marker.isBlank()) {
            throw new IllegalArgumentException("marker is required");
        }
        if (sourcePath == null || sourcePath.isBlank()) {
            throw new IllegalArgumentException("sourcePath is required");
        }
        if (scope == null) {
            throw new IllegalArgumentException("scope is required");
        }
        if (confidence == null) {
            throw new IllegalArgumentException("confidence is required");
        }
    }
}
