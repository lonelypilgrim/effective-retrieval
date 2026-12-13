package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Objects;

/**
 * One step in a bounded {@code explain_flow} narrative.
 *
 * <p>Feature 060 added the trailing {@link #accessMode} component. Allowed values are
 * {@code "read"} (derived from {@code linkType == "reads"}), {@code "write"} (derived from
 * {@code linkType == "writes"}), {@code "both"} (reserved for a future single-step variant
 * that aggregates both directions for the same (source, target) pair — the engine never
 * collapses two distinct steps into {@code "both"}), and {@code null} for every other hop.
 */
public record FlowStep(
        int order,
        int distance,
        String sourceArtifactId,
        String artifactId,
        String artifactKind,
        String displayName,
        String qualifiedName,
        String architecturalRole,
        String linkId,
        String linkType,
        Confidence confidence,
        double confidenceWeight,
        String reason,
        String producer,
        String generationId,
        String sourceLocation,
        List<Evidence> evidence,
        String accessMode
) {
    public FlowStep(
            int order,
            int distance,
            String sourceArtifactId,
            String artifactId,
            String artifactKind,
            String displayName,
            String qualifiedName,
            String architecturalRole,
            String linkId,
            String linkType,
            Confidence confidence,
            String reason,
            String producer,
            String generationId,
            String sourceLocation,
            List<Evidence> evidence
    ) {
        this(order, distance, sourceArtifactId, artifactId, artifactKind, displayName, qualifiedName,
                architecturalRole, linkId, linkType, confidence, confidence == null ? 0.0 : confidence.weight(),
                reason, producer, generationId, sourceLocation, evidence, null);
    }

    public FlowStep {
        if (order < 1) {
            throw new IllegalArgumentException("order must be positive");
        }
        if (distance < 1) {
            throw new IllegalArgumentException("distance must be positive");
        }
        sourceArtifactId = required(sourceArtifactId, "sourceArtifactId");
        artifactId = required(artifactId, "artifactId");
        artifactKind = required(artifactKind, "artifactKind");
        displayName = blankToDefault(displayName, artifactId);
        qualifiedName = blankToDefault(qualifiedName, "");
        architecturalRole = blankToDefault(architecturalRole, "role.unknown");
        linkId = required(linkId, "linkId");
        linkType = required(linkType, "linkType");
        confidence = Objects.requireNonNull(confidence, "confidence");
        confidenceWeight = confidence.weight();
        reason = blankToDefault(reason, "");
        producer = required(producer, "producer");
        generationId = required(generationId, "generationId");
        sourceLocation = blankToNull(sourceLocation);
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        accessMode = blankToNull(accessMode);
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    private static String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
