package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.cluster.core.ClusterStorageDiagnostics;
import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** One per-call availability decision for cluster packets, architecture and artifact structure. */
public final class ClusterStateLoader {
    private ClusterStateLoader() { }

    public record LoadedCluster(ClusterSnapshotService service, String generation, List<Diagnostic> freshness) {
        public LoadedCluster { freshness = List.copyOf(freshness); }
    }

    public static LoadedCluster load(Path workspace, String currentGeneration) {
        var loaded = new ClusterPersistence().loadDetailed(workspace);
        if (loaded.availability() == ClusterStateStore.Availability.ABSENT) {
            return new LoadedCluster(null, "not-indexed", List.of());
        }
        if (!loaded.available()) {
            Diagnostic diagnostic = ClusterStorageDiagnostics.failure(loaded.failure(), currentGeneration,
                    ClusteringDiagnosticCodes.PRODUCER);
            return new LoadedCluster(null, currentGeneration, List.of(diagnostic));
        }
        var snapshot = loaded.snapshot();
        String effectiveCurrent = currentGeneration == null || currentGeneration.isBlank()
                ? snapshot.generationId() : currentGeneration;
        ClusterSnapshotService service = new DefaultClusterSnapshotService(snapshot, effectiveCurrent);
        List<Diagnostic> diagnostics = new ArrayList<>();
        if (loaded.recovered()) {
            diagnostics.add(ClusterStorageDiagnostics.recovered(snapshot.generationId(),
                    ClusteringDiagnosticCodes.PRODUCER));
        }
        if (service.isStale()) {
            diagnostics.add(new Diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Cluster snapshot generation differs from the current graph generation.", List.of(), null,
                    List.of(), Diagnostic.GENERIC_RECOMMENDED_ACTION, snapshot.generationId(),
                    ClusteringDiagnosticCodes.PRODUCER));
        }
        return new LoadedCluster(service, snapshot.generationId(), diagnostics);
    }
}
