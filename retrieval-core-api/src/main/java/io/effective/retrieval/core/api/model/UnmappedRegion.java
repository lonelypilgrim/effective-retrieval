package io.effective.retrieval.core.api.model;

/**
 * Feature 531 (FR-015): a changed region that seeded nothing. {@code side} and the lines are {@code null} for a
 * whole-file reason ({@code NOT_INDEXED}, {@code STALE_FILE}, {@code BINARY}, {@code SUBMODULE}, {@code MODE_ONLY},
 * {@code TOO_LARGE}); {@code typeId} is set only for {@code POINT_IN_TYPE_BODY}.
 */
public record UnmappedRegion(String path, String side, Integer startLine, Integer endLine, String reason,
        String typeId) {
}
