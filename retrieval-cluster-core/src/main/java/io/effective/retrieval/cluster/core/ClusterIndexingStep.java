package io.effective.retrieval.cluster.core;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;

public interface ClusterIndexingStep {
    void buildAndPersist(GraphSnapshot snapshot, Path workspacePath);

    /**
     * Feature 173 (rider c, FR-C2): the deterministic clustering-projection signature for this snapshot
     * under {@code overrides} — computed over the FINAL post-penalty/post-prune weighted owned-kind
     * adjacency Leiden consumes + the effective config. The coordinator compares it to the prior
     * persisted signature to decide whether to SKIP re-clustering (reuse the prior cluster snapshot +
     * lineage). The {@link #disabled()} no-op returns empty (rider inert).
     */
    default Optional<String> projectionSignature(GraphSnapshot snapshot,
                                                  ClusteringRuntimeOverrides overrides) {
        return Optional.empty();
    }

    /**
     * Feature 159 — runs clustering with a full per-project {@link ClusteringRuntimeOverrides} bundle
     * (algorithm/gamma/leidenMaxIterations/leidenSeed + the 081 dropUnclusteredOrphans flag) and a
     * diagnostic sink (for {@code clustering.orphans_dropped}, {@code clustering.algorithm_fallback},
     * {@code clustering.leiden_run}). The default delegates to the 2-arg form so the {@link #disabled()}
     * no-op and any 2-arg-only implementation are unaffected.
     */
    default void buildAndPersist(GraphSnapshot snapshot, Path workspacePath,
                                 ClusteringRuntimeOverrides overrides, Consumer<Diagnostic> diagnosticSink) {
        buildAndPersist(snapshot, workspacePath);
    }

    /**
     * Feature 081 — back-compat boolean overload (orphan-drop only). Re-expressed (159) as a thin
     * default that wraps the boolean into a {@link ClusteringRuntimeOverrides} and delegates to the
     * full overload, so there remains exactly ONE real implementation in {@link DefaultClusterIndexingStep}.
     */
    default void buildAndPersist(GraphSnapshot snapshot, Path workspacePath,
                                 boolean dropUnclusteredOrphans, Consumer<Diagnostic> diagnosticSink) {
        buildAndPersist(snapshot, workspacePath,
                ClusteringRuntimeOverrides.dropOrphansOnly(dropUnclusteredOrphans), diagnosticSink);
    }

    static ClusterIndexingStep disabled() {
        return (snapshot, workspacePath) -> {};
    }
}
