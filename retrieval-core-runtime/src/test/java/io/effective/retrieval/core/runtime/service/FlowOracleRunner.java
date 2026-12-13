package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 197 (T004/T005, plan Q3) — drives the FROZEN {@link FlowExplanationEngineOracle} through a
 * faithful transcription of the {@code RetrievalService.explainFlow} PRELUDE (status/freshness/
 * snapshot-load/stale-detection/legacy-entry-resolution/entry-existence), so the oracle engine
 * receives EXACTLY the inputs the production engine receives for the same query: the same pinned
 * snapshot instance (via the SAME store), the same {@code service::getArtifact} lookup, the same
 * generationId/freshness/initialDiagnostics.
 *
 * <p>The prelude itself is NOT changed by feature 197; its transcription is validated by the
 * pre-change GREEN parity run (oracle == unchanged production for every shape — plan R1), so any
 * later parity failure isolates to the three inverted enrichment sites.
 */
final class FlowOracleRunner {
    private FlowOracleRunner() {
    }

    static FlowExplanationResult explainFlowViaOracle(RetrievalService service, LuceneArtifactSearch lucene,
                                                      GraphSnapshotStore graphStore, Path projectRoot,
                                                      FlowExplanationQuery query) {
        FlowExplanationQuery effectiveQuery = query == null ? new FlowExplanationQuery(null) : query;
        String entryId = originLabel(effectiveQuery.entryArtifactId());
        RetrievalStatus currentStatus = service.status();
        String generationId = currentStatus.artifactGenerationId() == null
                ? "not-indexed"
                : currentStatus.artifactGenerationId();
        if (effectiveQuery.entryArtifactId() == null || effectiveQuery.entryArtifactId().isBlank()) {
            return new FlowExplanationResult(entryId, generationId, impactFreshness(currentStatus),
                    "0 flow step(s)", List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.INVALID_ENTRY_ID, DiagnosticSeverity.WARN,
                            "Flow explanation requires a non-blank entry artifact ID.",
                            List.of(), generationId, Map.of())));
        }
        if ("NOT_INDEXED".equals(currentStatus.freshness())) {
            return new FlowExplanationResult(entryId, "not-indexed", GenerationFreshnessState.NOT_INDEXED,
                    "0 flow step(s)", List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.NOT_INDEXED, DiagnosticSeverity.WARN,
                            "Flow explanation requires an indexed project.",
                            List.of(entryId), generationId, Map.of())));
        }

        List<Diagnostic> flowDiagnostics = new ArrayList<>();
        GenerationFreshnessState freshnessState = impactFreshness(currentStatus);
        if (freshnessState == GenerationFreshnessState.STALE) {
            flowDiagnostics.add(serviceDiagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Lucene and graph generations differ.", generationId));
        }

        GraphSnapshot snapshot;
        try {
            snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        } catch (RuntimeException ex) {
            return new FlowExplanationResult(entryId, generationId, GenerationFreshnessState.STALE,
                    "0 flow step(s)", List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.GRAPH_UNAVAILABLE, DiagnosticSeverity.WARN,
                            "Graph snapshot is missing or unreadable.",
                            List.of(entryId), generationId, Map.of())));
        }
        boolean snapshotIsStale = lucene.currentGenerationId()
                .map(generation -> !generation.equals(snapshot.graphGenerationId()))
                .orElse(true);
        if (snapshotIsStale && freshnessState != GenerationFreshnessState.STALE) {
            freshnessState = GenerationFreshnessState.STALE;
            flowDiagnostics.add(serviceDiagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Lucene and loaded graph snapshot generations differ.", generationId));
        }
        DatabaseTableReferenceResolver.Resolution tableReference = resolveTableReference(lucene, entryId,
                effectiveQuery.controls().maxResults(), generationId);
        flowDiagnostics.addAll(tableReference.diagnostics());
        if (tableReference.ambiguous()) {
            return new FlowExplanationResult(entryId, generationId, freshnessState, "0 flow step(s)",
                    List.of(), null, flowDiagnostics);
        }
        entryId = tableReference.resolvedId();
        boolean exists = lucene.getById(entryId).isPresent() || snapshot.exists(entryId);
        if (!exists) {
            return new FlowExplanationResult(entryId, generationId, freshnessState, "0 flow step(s)",
                    List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.ENTRY_NOT_FOUND, DiagnosticSeverity.WARN,
                            "Entry artifact not found: " + entryId,
                            List.of(entryId), generationId, Map.of("entryArtifactId", entryId))));
        }
        FlowExplanationQuery resolvedQuery = new FlowExplanationQuery(entryId, effectiveQuery.controls(),
                effectiveQuery.allowedArtifactKinds(), effectiveQuery.cursor());
        return new FlowExplanationEngineOracle().explain(resolvedQuery, snapshot, service::getArtifact,
                freshnessState, generationId, flowDiagnostics);
    }

    private static DatabaseTableReferenceResolver.Resolution resolveTableReference(
            LuceneArtifactSearch lucene, String artifactId, int maxCandidates, String generationId) {
        DatabaseTableReferenceResolver resolver = new DatabaseTableReferenceResolver();
        int boundedMax = Math.max(2, maxCandidates);
        return resolver.resolve(artifactId, lucene::getById,
                legacyId -> lucene.findByLegacyId(legacyId, boundedMax + 1),
                boundedMax, generationId);
    }

    private static GenerationFreshnessState impactFreshness(RetrievalStatus status) {
        return switch (status.freshness()) {
            case "FRESH", "CURRENT" -> GenerationFreshnessState.CURRENT;
            case "STALE" -> GenerationFreshnessState.STALE;
            default -> GenerationFreshnessState.NOT_INDEXED;
        };
    }

    private static String originLabel(String artifactId) {
        if (artifactId == null) {
            return "<null>";
        }
        return artifactId.isBlank() ? "<blank>" : artifactId.trim();
    }

    private static Diagnostic serviceDiagnostic(String code, DiagnosticSeverity severity, String message,
                                                String generationId) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Use the indexed retrieval path or rebuild the index.",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, "core-runtime");
    }

    private static Diagnostic flowDiagnostic(String code, DiagnosticSeverity severity, String message,
                                             List<String> affectedArtifactIds, String generationId,
                                             Map<String, Object> details) {
        return new Diagnostic(code, severity, message, affectedArtifactIds, null, List.of(),
                "Inspect the flow request, controls, index freshness, or graph snapshot.",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, "core-runtime",
                details);
    }
}
