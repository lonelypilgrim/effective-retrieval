package io.effective.retrieval.core.api.model.structure;

import io.effective.retrieval.core.api.model.Artifact;

/**
 * Compact identity block for the {@code describe_artifact_structure} surface
 * (Feature 058). Carries only small identity fields — never large/raw fields
 * such as {@code searchableText}.
 */
public record ArtifactIdentity(
        String id,
        String kind,
        String module,
        String name,
        String qualifiedName,
        String summary,
        String sourceLocation,
        String producer
) {
    public static ArtifactIdentity of(Artifact a) {
        return new ArtifactIdentity(
                a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(),
                a.summary(), a.sourceLocation(), a.producer());
    }
}
