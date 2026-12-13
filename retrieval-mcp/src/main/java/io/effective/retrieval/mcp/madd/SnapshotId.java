package io.effective.retrieval.mcp.madd;

/**
 * Feature 179 (FR-030) — the {@code index:<artifactGenerationId>:<graphGenerationId>} stable
 * identifier of the index/snapshot an answer was computed against. No git-SHA component (none exists
 * in the index identity — spec Clarifications). Stamped on EVERY MADD envelope.
 */
public final class SnapshotId {
    private SnapshotId() {
    }

    public static String of(String artifactGenerationId, String graphGenerationId) {
        return "index:" + normalize(artifactGenerationId) + ":" + normalize(graphGenerationId);
    }

    private static String normalize(String generationId) {
        return generationId == null || generationId.isBlank() ? "none" : generationId;
    }
}
