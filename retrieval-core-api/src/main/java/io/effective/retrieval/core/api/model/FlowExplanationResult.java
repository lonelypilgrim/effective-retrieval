package io.effective.retrieval.core.api.model;

import java.util.List;

public record FlowExplanationResult(
        String entryArtifactId,
        String generationId,
        GenerationFreshnessState freshnessState,
        String summary,
        List<FlowStep> steps,
        ContinuationMetadata continuation,
        List<Diagnostic> diagnostics,
        ResponseConfidence responseConfidence,
        List<FlowDataStore> dataStoresReached
) {
    public FlowExplanationResult {
        if (entryArtifactId == null || entryArtifactId.isBlank()) {
            throw new IllegalArgumentException("entryArtifactId is required");
        }
        entryArtifactId = entryArtifactId.trim();
        generationId = generationId == null || generationId.isBlank() ? "not-indexed" : generationId.trim();
        freshnessState = freshnessState == null ? GenerationFreshnessState.NOT_INDEXED : freshnessState;
        steps = List.copyOf(steps == null ? List.of() : steps);
        summary = summary == null || summary.isBlank() ? steps.size() + " flow step(s)" : summary.trim();
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        responseConfidence = responseConfidence == null
                ? ResponseConfidenceCalculator.fromFlowSteps(steps)
                : responseConfidence;
        // Feature 072 — additive; defaults to empty for back-compat callers.
        dataStoresReached = List.copyOf(dataStoresReached == null ? List.of() : dataStoresReached);
    }

    /** Back-compat (pre-072): no dataStoresReached. */
    public FlowExplanationResult(
            String entryArtifactId,
            String generationId,
            GenerationFreshnessState freshnessState,
            String summary,
            List<FlowStep> steps,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics,
            ResponseConfidence responseConfidence
    ) {
        this(entryArtifactId, generationId, freshnessState, summary, steps, continuation, diagnostics,
                responseConfidence, List.of());
    }

    /** Back-compat (pre-058): no responseConfidence, no dataStoresReached. */
    public FlowExplanationResult(
            String entryArtifactId,
            String generationId,
            GenerationFreshnessState freshnessState,
            String summary,
            List<FlowStep> steps,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics
    ) {
        this(entryArtifactId, generationId, freshnessState, summary, steps, continuation, diagnostics, null,
                List.of());
    }
}
