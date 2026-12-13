package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.cluster.core.ClusterStorageDiagnostics;
import io.effective.retrieval.cluster.core.ClusteringProjectionSignature;
import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/** Read-only reuse eligibility and explicit disabled retirement; enabled reset belongs to the step. */
public final class ClusterIndexingLifecycle {
    private static final Set<String> RETRY_CODES = Set.of(ClusteringDiagnosticCodes.LOAD_ERROR,
            ClusteringDiagnosticCodes.PERSIST_ERROR, ClusteringDiagnosticCodes.INVALIDATE_ERROR);

    private ClusterIndexingLifecycle() { }

    public static boolean canReuse(Path workspace, String expectedSignature, Optional<IndexingManifest> prior) {
        if (!verifiedPrior(prior) || !ClusteringProjectionSignature.isCurrentPolicy(expectedSignature)) {
            return false;
        }
        var loaded = new ClusterPersistence().loadDetailed(workspace);
        return loaded.availability() == ClusterStateStore.Availability.AVAILABLE && loaded.reference() != null
                && expectedSignature.equals(loaded.projectionSignature());
    }

    public static boolean canSkipNoOp(Path workspace, boolean enabled, String expectedSignature,
                                       Optional<IndexingManifest> prior) {
        if (enabled) {
            return canReuse(workspace, expectedSignature, prior);
        }
        return verifiedPrior(prior) && new ClusterPersistence().loadDetailed(workspace).availability()
                == ClusterStateStore.Availability.ABSENT;
    }

    public static void invalidate(Path workspace, String generation, Consumer<Diagnostic> sink) {
        // A failure to establish durable intent propagates to the core publication guard.
        var outcome = new ClusterPersistence().invalidate(workspace);
        for (var warning : outcome.warnings()) {
            sink.accept(ClusterStorageDiagnostics.failure(warning, generation, "clustering"));
        }
    }

    private static boolean verifiedPrior(Optional<IndexingManifest> prior) {
        return prior.isPresent() && prior.get().diagnostics().stream()
                .noneMatch(diagnostic -> RETRY_CODES.contains(diagnostic.code()));
    }
}
