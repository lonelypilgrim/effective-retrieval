package io.effective.retrieval.core.api.model.claims;

import java.util.Objects;

/**
 * Feature 496 (FR-007, data-model.md): a real artifact near a reference that failed to resolve.
 *
 * @param id            the artifact id; always resolvable in the generation that produced the verdict
 * @param qualifiedName the artifact's qualified name, or null when it has none
 * @param kind          the artifact's kind (an {@code Artifact} always has one)
 * @param distance      the optimal string alignment distance of the lowercased written name to the artifact's
 *                      lowercased simple name or, on the member rung, the nearer of that and its qualified-name
 *                      member segment; 0..2
 */
public record ClaimCandidate(String id, String qualifiedName, String kind, int distance) {

    /** The near-miss bound, in edits (feature 317's {@code NEAR_MISS_MAX_EDITS}). */
    public static final int MAX_DISTANCE = 2;

    public ClaimCandidate {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("candidate id must not be blank");
        }
        if (distance < 0 || distance > MAX_DISTANCE) {
            throw new IllegalArgumentException("candidate distance must be 0.." + MAX_DISTANCE + " (was " + distance + ")");
        }
    }
}
