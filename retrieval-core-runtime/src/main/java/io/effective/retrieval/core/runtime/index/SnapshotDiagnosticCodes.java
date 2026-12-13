package io.effective.retrieval.core.runtime.index;

/**
 * Closed stable diagnostic-code namespace for snapshot export/import/bootstrap signals.
 *
 * <p>Mirrors {@code IndexDiagnosticCodes} style (feature 094).
 *
 * @since 094
 */
public final class SnapshotDiagnosticCodes {

    /** INFO: a bundle was successfully imported and the index is now FRESH at the bundle's generationId. */
    public static final String IMPORTED = "snapshot.imported";

    /** ERROR: SHA-256 recomputation does not match the stored digest; workspace is left unchanged. */
    public static final String INTEGRITY_FAILED = "snapshot.integrity_failed";

    /** ERROR: bundle envelope version is not {@code graph-snapshot.v1}; workspace is left unchanged. */
    public static final String VERSION_UNSUPPORTED = "snapshot.version_unsupported";

    /** ERROR: bundle is missing a required member (Lucene dir, graph snapshot, or index manifest). */
    public static final String BUNDLE_INCOMPLETE = "snapshot.bundle_incomplete";

    /**
     * ERROR: generationIds across bundle members are inconsistent, or the graph snapshot carries a
     * {@code schemaVersion} the loader rejects; workspace is left unchanged.
     */
    public static final String GENERATION_INCOHERENT = "snapshot.generation_incoherent";

    /**
     * WARN: the bundle's {@code profileHash} (computed at export time) differs from the importing
     * project's currently-resolved {@code profileHash}. Import succeeds; a re-index is recommended
     * to align the served index with the current profile configuration.
     */
    public static final String PROFILE_CHANGED = "snapshot.profile_changed";

    /** INFO: no bundle was found at the configured/default path; falling back to a full index. */
    public static final String NO_BUNDLE_FOUND = "snapshot.no_bundle_found";

    /**
     * ERROR: a ZIP entry inside the bundle has a path that would escape the extraction target
     * directory (Zip-Slip path traversal). Import aborts; workspace is left unchanged.
     */
    public static final String UNSAFE_ENTRY = "snapshot.unsafe_entry";

    /**
     * ERROR: the target workspace already has a coherent index and {@code overwrite} is false.
     * Use {@code overwrite=true} to replace the existing index.
     */
    public static final String INDEX_EXISTS = "snapshot.index_exists";

    /**
     * ERROR: an I/O error occurred during snapshot import.
     */
    public static final String IMPORT_ERROR = "snapshot.import_error";

    /**
     * ERROR: an I/O error occurred during snapshot export.
     */
    public static final String EXPORT_ERROR = "snapshot.export_error";

    /** ERROR: actual or declared archive usage exceeds a supported ceiling. */
    public static final String BUNDLE_LIMIT_EXCEEDED = "snapshot.bundle_limit_exceeded";

    private SnapshotDiagnosticCodes() {
        throw new UnsupportedOperationException("utility class");
    }
}
