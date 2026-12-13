package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;

/**
 * Read-time context handed to a {@link StructureProvider} (Feature 058). v1
 * exposes the subject artifact and the active per-section item limit. Providers
 * are pure functions of the artifact's own fields; bounded-neighbor access is a
 * deferred extension point (the generic relationships block is composed by core,
 * not by providers).
 */
public final class StructureContext {

    private final Artifact artifact;
    private final int maxItemsPerSection;

    public StructureContext(Artifact artifact, int maxItemsPerSection) {
        this.artifact = artifact;
        this.maxItemsPerSection = maxItemsPerSection;
    }

    public Artifact artifact() {
        return artifact;
    }

    public int maxItemsPerSection() {
        return maxItemsPerSection;
    }
}
