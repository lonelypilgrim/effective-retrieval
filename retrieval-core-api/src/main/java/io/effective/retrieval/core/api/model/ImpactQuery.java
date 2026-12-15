package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * An {@code impact} request. Feature 531 (FR-001): exactly one origin mode per request — {@code artifactId} (single
 * origin), {@code artifactIds} (an explicit list; {@code null} = not given, empty = given and empty) or
 * {@code diffSeeds} ({@code seedsFromDiff: true}). {@code modeConflict} records a combination the surface layer saw
 * that no mode allows (for example {@code baseRef} without {@code seedsFromDiff}), so the read model refuses it before
 * any git work.
 */
public record ImpactQuery(
        String artifactId,
        List<String> artifactIds,
        DiffSeedRequest diffSeeds,
        boolean modeConflict,
        RetrievalControls controls,
        String cursor
) {
    public ImpactQuery {
        artifactId = artifactId == null ? null : artifactId.trim();
        artifactIds = artifactIds == null ? null : List.copyOf(artifactIds);
        controls = controls == null ? RetrievalControls.defaults() : controls;
        // CLI builds a positional query with a null id before attaching the list or diff.
        // Keep those opaque tokens verbatim until the multi decoder checks length and grammar.
        if (cursor != null && cursor.isBlank()) cursor = null;
        if (cursor != null && artifactId != null) cursor = cursor.trim();
    }

    /** The pre-531 single-origin form. */
    public ImpactQuery(String artifactId, RetrievalControls controls, String cursor) {
        this(artifactId, null, null, false, controls, cursor);
    }

    /** Feature 531: true when this request is today's single-origin call (no other mode, no conflict). */
    public boolean singleOrigin() {
        return artifactIds == null && diffSeeds == null && !modeConflict;
    }
}
