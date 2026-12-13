package io.effective.retrieval.core.api.model;

/**
 * Feature 072 — a data-store artifact (kind {@code db.table}) reached by a flow,
 * surfaced in {@link FlowExplanationResult#dataStoresReached()} independent of
 * step pagination so an agent can see which tables a flow touches in one call.
 *
 * @param artifactId the reached data-store artifact id (stable; usable with get_artifact/trace_path)
 * @param name       the data-store display name
 * @param kind       the artifact kind (e.g. {@code db.table})
 * @param accessMode aggregated access across all reaching hops: {@code "read"}, {@code "write"},
 *                   {@code "both"}, or {@code null} when reached only via a non-access link type
 */
public record FlowDataStore(String artifactId, String name, String kind, String accessMode) {
    public FlowDataStore {
        if (artifactId == null || artifactId.isBlank()) {
            throw new IllegalArgumentException("artifactId is required");
        }
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("kind is required");
        }
        artifactId = artifactId.trim();
        kind = kind.trim();
        name = name == null ? "" : name.trim();
    }
}
