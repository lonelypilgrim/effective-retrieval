package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Bounded storage diagnostics shared by indexing and retrieval; never echoes exception content. */
public final class ClusterStorageDiagnostics {
    private static final Set<String> WARNING_CODES = Set.of(ClusteringDiagnosticCodes.LOAD_ERROR,
            ClusteringDiagnosticCodes.PERSIST_ERROR, ClusteringDiagnosticCodes.CLEANUP_ERROR,
            ClusteringDiagnosticCodes.INVALIDATE_ERROR, ClusteringDiagnosticCodes.HOOK_ERROR,
            ClusteringDiagnosticCodes.RECOVERED);

    private ClusterStorageDiagnostics() { }

    /** These optional outcomes remain visible without changing core generation freshness. */
    public static boolean isStorageWarning(Diagnostic diagnostic) {
        return diagnostic.severity() == DiagnosticSeverity.WARN && WARNING_CODES.contains(diagnostic.code());
    }

    public static Diagnostic failure(ClusterSnapshotLoadException failure, String generation, String producer) {
        if (generation == null || generation.isBlank()) {
            throw failure;
        }
        String code = switch (failure.operation()) {
            case LOAD -> ClusteringDiagnosticCodes.LOAD_ERROR;
            case PUBLISH -> ClusteringDiagnosticCodes.PERSIST_ERROR;
            case CLEANUP -> ClusteringDiagnosticCodes.CLEANUP_ERROR;
            case INVALIDATE -> ClusteringDiagnosticCodes.INVALIDATE_ERROR;
            case HOOK -> ClusteringDiagnosticCodes.HOOK_ERROR;
        };
        String message = switch (failure.operation()) {
            case LOAD -> "Cluster state is unavailable because its stored history could not be verified.";
            case PUBLISH -> "Cluster state could not be published; no new cluster commit was made.";
            case CLEANUP -> "Cluster state was committed, but cleanup or compatibility-view refresh could not finish.";
            case INVALIDATE -> "Cluster retirement is incomplete; earlier clusters remain unavailable.";
            case HOOK -> "Cluster state was committed, but the post-persist hook failed.";
        };
        String action = switch (failure.operation()) {
            case LOAD -> ClusteringDiagnosticCodes.STORAGE_RECOVERY_RECOMMENDED_ACTION;
            case PUBLISH -> failure.intentVisible() && failure.intentDurable()
                    ? "Previous cluster history was intentionally retired; its replacement is still pending. Resolve filesystem access or path obstructions and reindex to complete the reset."
                    : "Resolve filesystem access or path obstructions and reindex. Any prior committed history was retained.";
            case CLEANUP -> "Resolve filesystem access or path obstructions and reindex to finish cluster cleanup.";
            case INVALIDATE -> "Resolve filesystem access or path obstructions and reindex to finish intentional retirement.";
            case HOOK -> "Fix the post-persist hook; cluster storage is already committed.";
        };
        return new Diagnostic(code, DiagnosticSeverity.WARN, message,
                List.of(), null, List.of(), action,
                generation, producer, Map.of("category", failure.category().name().toLowerCase(Locale.ROOT),
                        "committed", failure.committed(), "intentVisible", failure.intentVisible(),
                        "intentDurable", failure.intentDurable()));
    }

    public static Diagnostic recovered(String generation, String producer) {
        return new Diagnostic(ClusteringDiagnosticCodes.RECOVERED, DiagnosticSeverity.WARN,
                "Using the verified previous committed cluster state.", List.of(), null, List.of(),
                "Reindex to repair the current cluster state from verified history.", generation, producer,
                Map.of("recovery", "previous_committed"));
    }

    public static Diagnostic lineageReset(String generation, String producer) {
        return new Diagnostic(ClusteringDiagnosticCodes.LINEAGE_RESET, DiagnosticSeverity.INFO,
                "New cluster history was committed after intentional retirement of the previous history.",
                List.of(), null, List.of(), "Previous cluster lineage was intentionally discarded.",
                generation, producer, Map.of("committed", true));
    }
}
