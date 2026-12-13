package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.Objects;

public record RoleClassificationContext(
        ProjectProfile projectProfile,
        String recordKind,
        Artifact artifact,
        Link link,
        Artifact sourceArtifact,
        Artifact targetArtifact,
        String generationId
) {
    public static final String ARTIFACT = "artifact";
    public static final String LINK = "link";

    public RoleClassificationContext {
        projectProfile = Objects.requireNonNull(projectProfile, "projectProfile");
        recordKind = requireRecordKind(recordKind);
        generationId = require(generationId, "generationId");
        boolean hasArtifact = artifact != null;
        boolean hasLink = link != null;
        if (hasArtifact == hasLink) {
            throw new IllegalArgumentException("Exactly one primary artifact or link is required");
        }
        if (ARTIFACT.equals(recordKind) && !hasArtifact) {
            throw new IllegalArgumentException("artifact record kind requires an artifact");
        }
        if (LINK.equals(recordKind) && !hasLink) {
            throw new IllegalArgumentException("link record kind requires a link");
        }
    }

    public static RoleClassificationContext forArtifact(
            ProjectProfile projectProfile,
            Artifact artifact,
            String generationId
    ) {
        return new RoleClassificationContext(projectProfile, ARTIFACT, artifact, null, null, null, generationId);
    }

    public static RoleClassificationContext forLink(
            ProjectProfile projectProfile,
            Link link,
            Artifact sourceArtifact,
            Artifact targetArtifact,
            String generationId
    ) {
        return new RoleClassificationContext(projectProfile, LINK, null, link, sourceArtifact, targetArtifact,
                generationId);
    }

    private static String requireRecordKind(String value) {
        String kind = require(value, "recordKind");
        if (!ARTIFACT.equals(kind) && !LINK.equals(kind)) {
            throw new IllegalArgumentException("recordKind must be artifact or link: " + value);
        }
        return kind;
    }

    private static String require(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
