package io.effective.retrieval.core.api.model;

/**
 * Constants sibling for {@link GraphSnapshot} schema versions (FR-017).
 *
 * <p>The literal {@code "graph-snapshot.v1"} MUST NOT appear outside this
 * file, the load-path version check in
 * {@code io.effective.retrieval.graph.snapshot.GraphSnapshotStore}, and
 * test fixtures &mdash; enforced by
 * {@code GraphSnapshotSchemaVersionLiteralAuditTest} (feature 055).
 *
 * <p>This class is final and non-instantiable. References use
 * {@link #GRAPH_SNAPSHOT_V1} directly; no enum or stateful holder is needed
 * because the schema version is a single string constant whose value
 * defines the on-disk wire format compatibility window.
 */
public final class GraphSnapshotSchemaVersions {

    /**
     * Current and only supported on-disk schema version for
     * {@code graph-snapshot.json}. Stable since feature 001; preserved
     * through features 054 and 055 (wire format unchanged across both).
     */
    public static final String GRAPH_SNAPSHOT_V1 = "graph-snapshot.v1";

    private GraphSnapshotSchemaVersions() {
        // utility class
    }
}
