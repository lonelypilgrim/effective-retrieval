package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Export, verify, and atomic-import of {@code graph-snapshot.v1} bundles (feature 094).
 *
 * <p><b>Bundle format:</b> a ZIP archive with entries in a defined order:
 * <ol>
 *   <li>Lucene segment files (sorted, from {@code lucene/artifacts/}), {@code write.lock} excluded.</li>
 *   <li>{@code graph-snapshot.json}</li>
 *   <li>{@code index-manifest.json}</li>
 *   <li>{@code bundle-manifest.json} (written LAST — carries the SHA-256 digest)</li>
 * </ol>
 *
 * <p><b>Digest (FR-015):</b> SHA-256 over the archive byte-stream in member order — sorted Lucene paths,
 * then {@code graph-snapshot.json}, then {@code index-manifest.json}; {@code bundle-manifest.json}
 * is excluded from the digest.
 *
 * <p>Verification and import validate the same private, bounded candidate. Import promotes its
 * verified serving files on the workspace filesystem in Lucene, graph, then manifest order.
 *
 * @since 094
 */
public class SnapshotBundleStore {

    // Feature 252 (FR-005): per-class JUL logger for swallowed bundle-cleanup diagnostics. JUL defaults to
    // stderr (no ConsoleHandler/stdout sink) so MCP stdio JSON-RPC framing is not corrupted (FR-009).
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(SnapshotBundleStore.class.getName());

    @FunctionalInterface
    interface SourceOpener {
        InputStream open(Path path) throws IOException;
    }

    @FunctionalInterface
    interface ImportObserver {
        void at(String point) throws IOException;
    }

    private final SourceOpener source;
    private final ImportObserver observer;
    private final BundleLimits limits;

    public SnapshotBundleStore() {
        this(Files::newInputStream, point -> {}, BundleLimits.DEFAULT);
    }

    SnapshotBundleStore(SourceOpener source, ImportObserver observer, BundleLimits limits) {
        this.source = source;
        this.observer = observer;
        this.limits = limits;
    }

    // --- Export ---

    /**
     * Exports the three workspace artifacts from {@code workspace} into a single bundle at
     * {@code bundleTarget}. The {@code profileHash} is the exporting project's currently-resolved
     * profile hash, captured at export time (FR-018).
     *
     * @param workspace    the workspace dir (e.g. {@code .effective-retrieval/})
     * @param bundleTarget target path for the bundle file (created/replaced)
     * @param profileHash  the project's resolved profile hash at export time
     */
    public void export(Path workspace, Path bundleTarget, String profileHash) throws IOException {
        if (!Files.isDirectory(workspace)) {
            throw new IOException("Snapshot workspace does not exist.");
        }
        var lock = new IndexWriterLock().tryAcquireWorkspace(workspace);
        if (lock.isEmpty()) {
            throw new IOException("index.concurrent_call: a writer already owns this workspace.");
        }
        try (var owner = lock.get()) {
            export(workspace, bundleTarget, profileHash, owner);
        }
    }

    BundleExport.Result export(Path workspace, Path bundleTarget, String profileHash, IndexWriterLock.LockHandle owner)
            throws IOException {
        owner.requireWorkspace(workspace);
        return BundleExport.export(workspace, bundleTarget, profileHash, limits);
    }

    // --- Verify ---

    /**
     * Verifies the bundle at {@code bundleSource}. Returns an empty list when the bundle is valid.
     * Returns a list with ERROR diagnostics for each failure; workspace is NEVER modified.
     */
    public List<Diagnostic> verify(Path bundleSource) {
        try (var candidate = BundleArchive.stage(bundleSource, null, source, limits)) {
            return List.of();
        } catch (BundleArchive.Failure failure) {
            return List.of(error(failure.code, failure.getMessage()));
        } catch (IOException failure) {
            LOG.log(java.util.logging.Level.FINE, "Snapshot bundle verification failed", failure);
            return List.of(error(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE, "Cannot read snapshot bundle."));
        }
    }

    /** Import only the files and metadata from the acquired, verified archive. */
    public List<Diagnostic> importInto(Path bundleSource, Path workspace, boolean overwrite) throws IOException {
        var lock = new IndexWriterLock().tryAcquireWorkspace(workspace);
        if (lock.isEmpty()) {
            return List.of(IndexingCoordinator.writerBusyDiagnostic());
        }
        try (var owner = lock.get()) {
            return importVerified(bundleSource, workspace, overwrite, owner).diagnostics();
        }
    }

    Imported importVerified(Path bundleSource, Path workspace, boolean overwrite,
                            IndexWriterLock.LockHandle owner) throws IOException {
        owner.requireWorkspace(workspace);
        try (var candidate = BundleArchive.stage(bundleSource, workspace, source, limits)) {
            if (!overwrite && (workspaceIsCoherent(workspace) || SnapshotImportTransaction.hasPriorServingSlots(workspace))) {
                return Imported.refused(error(SnapshotDiagnosticCodes.INDEX_EXISTS,
                        "Workspace already has a coherent index. Use overwrite to replace it."));
            }
            SnapshotImportTransaction.recover(workspace, observer);
            cleanOrphanedTmpDirs(workspace, candidate.scratch());
            SnapshotImportTransaction.publish(workspace, candidate.payload(), candidate.manifest().generationId(),
                    candidate.degraded(), candidate.graphBytes(), observer);

            return new Imported(candidate.manifest(), candidate.degraded(), List.of());
        } catch (BundleArchive.Failure failure) {
            LOG.log(java.util.logging.Level.FINE, "Snapshot import candidate refused", failure);
            return Imported.refused(error(failure.code, failure.getMessage()));
        }
    }

    record Imported(BundleManifest manifest, boolean degraded, List<Diagnostic> diagnostics) {
        static Imported refused(Diagnostic diagnostic) {
            return new Imported(null, false, List.of(diagnostic));
        }
    }

    private static boolean workspaceIsCoherent(Path workspace) {
        Path manifestPath = workspace.resolve("index-manifest.json");
        Path graphPath = workspace.resolve("graph-snapshot.json");
        Path lucenePath = workspace.resolve("lucene").resolve("artifacts");
        return Files.exists(manifestPath) && Files.exists(graphPath) && Files.exists(lucenePath);
    }

    void recover(Path workspace, IndexWriterLock.LockHandle owner) {
        owner.requireWorkspace(workspace);
        SnapshotImportTransaction.recover(workspace, observer);
        cleanOrphanedTmpDirs(workspace, null);
    }

    static void cleanOrphanedTmpDirs(Path workspace, Path keep) {
        if (!Files.exists(workspace)) return;
        try (Stream<Path> list = Files.list(workspace)) {
            list.filter(p -> !p.equals(keep) && p.getFileName().toString().startsWith("import-tmp-"))
                .forEach(p -> {
                    try {
                        deleteRecursive(p);
                    } catch (IOException ex) {
                        // Feature 252 (site 8, FINE/FR-006): per-entry cleanup; FINE to avoid flooding.
                        LOG.log(java.util.logging.Level.FINE,
                                "orphaned tmp dir cleanup failed for " + p, ex);
                    }
                });
        } catch (IOException ex) {
            // Feature 252 (site 9, FINE/FR-006): workspace listing cleanup; FINE to avoid flooding.
            LOG.log(java.util.logging.Level.FINE,
                    "orphaned tmp dir listing failed for " + workspace, ex);
        }
    }

    static void deleteRecursive(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static final String SNAPSHOT_PRODUCER = "core-runtime";
    private static final String SNAPSHOT_PLACEHOLDER_GEN = "snapshot-diagnostic";

    static Diagnostic error(String code, String message) {
        String guidance = SnapshotDiagnosticCodes.BUNDLE_LIMIT_EXCEEDED.equals(code)
                ? "Export a supported bundle or reindex locally." : "Re-run snapshot export to regenerate the bundle.";
        return new Diagnostic(code, DiagnosticSeverity.ERROR, message,
                List.of(), null, List.of(), guidance, SNAPSHOT_PLACEHOLDER_GEN, SNAPSHOT_PRODUCER);
    }

    static Diagnostic warn(String code, String message) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, message,
                List.of(), null, List.of(), "Re-index after reviewing the profile change.",
                SNAPSHOT_PLACEHOLDER_GEN, SNAPSHOT_PRODUCER);
    }

    static Diagnostic info(String code, String message) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, message,
                List.of(), null, List.of(), null,
                SNAPSHOT_PLACEHOLDER_GEN, SNAPSHOT_PRODUCER);
    }

}
