package io.effective.retrieval.cluster.core;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class DefaultClusterIndexingStep implements ClusterIndexingStep {

    private final ClusteringLinkScope registry;
    private final ClusteringConfig config;
    private final ClusterPersistence persistence;
    private final ClusterPostProcessor postProcessor;
    private final ClusterSnapshotBuilder snapshotBuilder;
    private final GraphProjection graphProjection;
    private Consumer<List<ClusterRecord>> postPersistHook = clusters -> {};

    public DefaultClusterIndexingStep(ClusteringLinkScope registry,
                                      ClusteringConfig config) {
        this(registry, config, new ClusterPersistence());
    }

    DefaultClusterIndexingStep(ClusteringLinkScope registry, ClusteringConfig config,
                              ClusterPersistence persistence) {
        this.registry = registry;
        this.config = config;
        this.persistence = java.util.Objects.requireNonNull(persistence);
        this.postProcessor = new ClusterPostProcessor();
        this.snapshotBuilder = new ClusterSnapshotBuilder();
        this.graphProjection = new GraphProjection();
    }

    public void setPostPersistHook(Consumer<List<ClusterRecord>> hook) {
        this.postPersistHook = hook != null ? hook : clusters -> {};
    }

    @Override
    public void buildAndPersist(GraphSnapshot snapshot, Path workspacePath) {
        // No-sink callers must observe typed failures rather than silently discarding them.
        run(snapshot, workspacePath, config, null);
    }

    /**
     * Feature 173 (rider c, FR-C2): project the snapshot under {@code overrides} and compute the
     * signature over the FINAL post-penalty/post-prune weighted owned-kind adjacency (the EXACT input
     * Leiden consumes) + the effective config. Computed from the SAME {@code GraphProjection.project}
     * the {@link #run} pipeline uses, so no separate re-derivation can drift.
     */
    @Override
    public java.util.Optional<String> projectionSignature(GraphSnapshot snapshot,
                                                           ClusteringRuntimeOverrides overrides) {
        ClusteringConfig effectiveConfig = overrides != null ? overrides.applyTo(config) : config;
        ClusteringGraph graph = graphProjection.project(snapshot, registry, effectiveConfig);
        return java.util.Optional.of(ClusteringProjectionSignature.of(graph, effectiveConfig));
    }

    /**
     * Feature 159 — the single real implementation: applies the full {@link ClusteringRuntimeOverrides}
     * bundle onto this step's base config (one fold point in {@code overrides.applyTo}) and runs the
     * pipeline, forwarding all clustering diagnostics to the sink.
     */
    @Override
    public void buildAndPersist(GraphSnapshot snapshot, Path workspacePath,
                                ClusteringRuntimeOverrides overrides, Consumer<Diagnostic> diagnosticSink) {
        ClusteringConfig effectiveConfig = overrides != null ? overrides.applyTo(config) : config;
        run(snapshot, workspacePath, effectiveConfig, diagnosticSink);
    }

    private void run(GraphSnapshot snapshot, Path workspacePath, ClusteringConfig effectiveConfig,
                     Consumer<Diagnostic> diagnosticSink) {
        String generationId = snapshot.graphGenerationId();

        var prior = persistence.loadDetailed(workspacePath);
        boolean pendingReset = prior.pendingInvalidation();
        if (!pendingReset && prior.availability() == ClusterStateStore.Availability.UNAVAILABLE) {
            reportFailure(prior.failure(), generationId, diagnosticSink);
            return;
        }
        if (prior.recovered() && diagnosticSink != null) {
            if (generationId == null || generationId.isBlank()) {
                throw new ClusterSnapshotLoadException(ClusterSnapshotLoadException.Operation.LOAD,
                        ClusterSnapshotLoadException.Category.INCOMPLETE,
                        "Recovered cluster state requires a real diagnostic generation", null, false, false, false);
            }
            diagnosticSink.accept(ClusterStorageDiagnostics.recovered(generationId, "clustering"));
        }
        ClusterSnapshot previousSnapshot = prior.snapshot();

        // Build artifact kind index: artifactId → kind
        Map<String, String> artifactKindIndex = new HashMap<>();
        for (Artifact artifact : snapshot.artifacts()) {
            artifactKindIndex.put(artifact.id(), artifact.kind());
        }

        // Pipeline: project → select algorithm → post-process → build → persist
        ClusteringGraph graph = graphProjection.project(snapshot, registry, effectiveConfig);
        Map<String, String> rawAssignments =
                selectAndAssign(graph, effectiveConfig, generationId, diagnosticSink);

        ClusterPostProcessor.Result result = postProcessor.process(
                rawAssignments, graph, effectiveConfig, artifactKindIndex, previousSnapshot,
                generationId, diagnosticSink
        );

        ClusterSnapshot clusterSnapshot = snapshotBuilder.build(
                result.clusters(), result.memberships(), generationId
        );

        ClusterStateStore.PublishOutcome published;
        try {
            String signature = ClusteringProjectionSignature.of(graph, effectiveConfig);
            published = pendingReset
                    ? persistence.resetPending(workspacePath, clusterSnapshot, result.lineageEntries(), signature)
                    : persistence.publish(workspacePath, clusterSnapshot, result.lineageEntries(), signature);
        } catch (ClusterSnapshotLoadException failure) {
            if (failure.operation() == ClusterSnapshotLoadException.Operation.INVALIDATE && !failure.intentDurable()) {
                throw failure; // No durable retirement intent: the core publication guard must fail closed.
            }
            reportFailure(failure, generationId, diagnosticSink);
            return;
        }
        List<ClusterSnapshotLoadException> warnings = new ArrayList<>(published.warnings());
        try {
            postPersistHook.accept(result.clusters());
        } catch (RuntimeException failure) {
            warnings.add(new ClusterSnapshotLoadException(ClusterSnapshotLoadException.Operation.HOOK,
                    ClusterSnapshotLoadException.Category.CALLBACK, "Cluster post-persist hook failed", failure,
                    true, false, false));
        }
        if (published.intentionalReset() && diagnosticSink != null) {
            diagnosticSink.accept(ClusterStorageDiagnostics.lineageReset(generationId, "clustering"));
        }
        if (diagnosticSink == null && !warnings.isEmpty()) {
            var failure = warnings.getLast();
            warnings.stream().filter(warning -> warning != failure).forEach(failure::addSuppressed);
            throw failure;
        }
        for (var warning : warnings) {
            reportFailure(warning, generationId, diagnosticSink);
        }
    }

    private static void reportFailure(ClusterSnapshotLoadException failure, String generation,
                                      Consumer<Diagnostic> sink) {
        if (sink == null) {
            throw failure;
        }
        sink.accept(ClusterStorageDiagnostics.failure(failure, generation, "clustering"));
    }

    /**
     * Feature 159 — algorithm selection point (FR-001a/FR-003/FR-010/FR-011). Recognized values
     * (case-insensitive, trimmed): {@code "leiden"} (default) and {@code "wcc"}. An UNKNOWN, non-blank
     * value falls back to WCC and emits exactly one {@code clustering.algorithm_fallback} WARN — it
     * NEVER throws. When Leiden is selected, the {@code clustering.leiden_run} INFO is emitted here
     * (this is the only point that holds the snapshot {@code generationId} the Diagnostic ctor requires).
     * The WCC path is byte-identical to the pre-159 hard-coded call (parity golden T002 guards it).
     */
    Map<String, String> selectAndAssign(ClusteringGraph graph, ClusteringConfig config,
                                        String generationId, Consumer<Diagnostic> diagnosticSink) {
        Consumer<Diagnostic> sink = diagnosticSink != null ? diagnosticSink : d -> { };
        String algorithm = config.algorithm() == null ? "" : config.algorithm().trim();

        if (algorithm.equalsIgnoreCase("wcc")) {
            return new WCCClusterAlgorithm().assignComponents(graph, config);
        }

        if (algorithm.equalsIgnoreCase("leiden")) {
            LeidenClusterAlgorithm.LeidenResult leidenResult = new LeidenClusterAlgorithm().run(graph, config);
            emitLeidenRun(leidenResult, generationId, sink);
            return leidenResult.assignments();
        }

        // Unknown, non-blank value → WCC fallback + one WARN (never throw). A blank/null algorithm is
        // treated as the default leiden by the equalsIgnoreCase above only if it equals "leiden"; an
        // empty string is genuinely unknown and falls back here too (defaults() always yields "leiden").
        emitAlgorithmFallback(algorithm, generationId, sink);
        return new WCCClusterAlgorithm().assignComponents(graph, config);
    }

    private static void emitLeidenRun(LeidenClusterAlgorithm.LeidenResult result, String generationId,
                                      Consumer<Diagnostic> sink) {
        if (generationId == null || generationId.isBlank()) {
            return; // Diagnostic ctor requires a non-blank generationId; a (test) caller may omit one.
        }
        sink.accept(new Diagnostic(
                "clustering.leiden_run",
                DiagnosticSeverity.INFO,
                "Leiden clustering completed: " + result.iterations() + " iteration(s), "
                        + result.rawClusterCount() + " raw cluster(s) before post-processing, "
                        + result.isolatedNodeCount() + " isolated node(s).",
                List.of(),
                "clustering",
                List.of(),
                "Tune pluginSettings.clustering.gamma to adjust cluster granularity.",
                generationId,
                "clustering",
                Map.of("iterations", result.iterations(),
                        "rawClusterCount", result.rawClusterCount(),
                        "isolatedNodeCount", result.isolatedNodeCount())));
    }

    private static void emitAlgorithmFallback(String observedValue, String generationId,
                                              Consumer<Diagnostic> sink) {
        if (generationId == null || generationId.isBlank()) {
            return;
        }
        sink.accept(new Diagnostic(
                "clustering.algorithm_fallback",
                DiagnosticSeverity.WARN,
                "Unknown clustering algorithm '" + observedValue + "'; falling back to wcc.",
                List.of(),
                "retrieval-profile.yml",
                List.of(),
                "Set pluginSettings.clustering.algorithm to 'leiden' or 'wcc'.",
                generationId,
                "clustering",
                Map.of("observedValue", observedValue, "fallbackAlgorithm", "wcc")));
    }
}
