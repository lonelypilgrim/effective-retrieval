package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 203 — closed diagnostic codes for the cluster-reading surfaces' honest-empty / honest-zero
 * explanations. Mirrors {@link TestCoverageDiagnosticCodes}: namespaced {@code namespace.name}
 * constants validated by the shared {@link NamespacedName} convention, surfaced through the existing
 * structured {@link Diagnostic} channel.
 *
 * <p>The vocabulary consolidates the nine {@code clustering.*} literals previously inline in
 * {@code ClusterRetrievalService} plus the new {@link #NO_CLUSTERS} honest-zero code (10 codes).
 * {@code clustering.orphans_dropped} is intentionally NOT migrated here — it is emitted by
 * {@code retrieval-cluster-core} ({@code ClusterPostProcessor}), a different module, and is not one of
 * the inline {@code ClusterRetrievalService} literals. Recovery codes also serve optional indexing storage outcomes.
 *
 * <p>This is a maintainability convention (a closed {@code all()} list), NOT a build-enforced seam —
 * {@link Diagnostic} validates only the {@code namespace.name} code FORMAT, not registry membership.
 */
public final class ClusteringDiagnosticCodes {

    /** Producer string the cluster-reading surfaces stamp on their diagnostics. */
    public static final String PRODUCER = "core-runtime";

    /** Cluster snapshot absent — clustering disabled or the project was never indexed with clustering. */
    public static final String NOT_INDEXED = "clustering.not_indexed";

    /** Snapshot present but holds zero clusters (clustering ran; the corpus produced none). */
    public static final String NO_CLUSTERS = "clustering.no_clusters";

    public static final String ARTIFACT_NOT_FOUND = "clustering.artifact_not_found";
    public static final String ARTIFACT_NOT_CLUSTERED = "clustering.artifact_not_clustered";
    public static final String CLUSTER_NOT_FOUND = "clustering.cluster_not_found";
    public static final String TRUNCATED = "clustering.truncated";
    public static final String STALE_CURSOR = "clustering.stale_cursor";
    public static final String INVALID_CURSOR = "clustering.invalid_cursor";
    public static final String RECORD_NOTE = "clustering.record_note";
    public static final String DUPLICATE_MEMBERSHIP = "clustering.duplicate_membership";

    public static final String LOAD_ERROR = "clustering.load_error";
    public static final String PERSIST_ERROR = "clustering.persist_error";
    public static final String CLEANUP_ERROR = "clustering.cleanup_error";
    public static final String INVALIDATE_ERROR = "clustering.invalidate_error";
    public static final String HOOK_ERROR = "clustering.hook_error";
    public static final String RECOVERED = "clustering.recovered";
    public static final String LINEAGE_RESET = "clustering.lineage_reset";

    /** Explicit intentional retirement is the recovery route when history cannot be verified. */
    public static final String STORAGE_RECOVERY_RECOMMENDED_ACTION =
            "Resolve filesystem access or path obstructions and back up any needed cluster metadata. "
                    + "Disable clustering and reindex to retire its history, then re-enable and reindex. "
                    + "This discards old cluster lineage; it does not reconstruct lost history.";

    /**
     * Single source of truth for the actionable not-indexed {@code recommendedAction} text. Names the
     * canonical {@code pluginSettings.clustering.enabled} setting so an agent can navigate from the
     * dead-end to the corrective action without external knowledge. Referenced by all three surfaces.
     */
    public static final String NOT_INDEXED_RECOMMENDED_ACTION =
            "Enable clustering via pluginSettings.clustering.enabled=true and reindex.";

    private static final List<String> ALL = List.of(
            NOT_INDEXED,
            NO_CLUSTERS,
            ARTIFACT_NOT_FOUND,
            ARTIFACT_NOT_CLUSTERED,
            CLUSTER_NOT_FOUND,
            TRUNCATED,
            STALE_CURSOR,
            INVALID_CURSOR,
            RECORD_NOTE,
            DUPLICATE_MEMBERSHIP,
            LOAD_ERROR,
            PERSIST_ERROR,
            CLEANUP_ERROR,
            INVALIDATE_ERROR,
            HOOK_ERROR,
            RECOVERED,
            LINEAGE_RESET
    );

    private ClusteringDiagnosticCodes() {
    }

    public static List<String> all() {
        return ALL;
    }
}
