package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.time.Instant;
import java.util.List;

public record AsyncIndexJobState(
        String jobId,
        String projectRoot,
        AsyncIndexState state,
        Instant requestedAt,
        Instant startedAt,
        Instant completedAt,
        String artifactGenerationId,
        String graphGenerationId,
        Integer queuePosition,
        long timeInStateSeconds,
        List<Diagnostic> diagnostics,
        IndexingValidationSummary validationSummary,
        String startingPublicationEpoch
) {
    public AsyncIndexJobState(String jobId, String projectRoot, AsyncIndexState state, Instant requestedAt,
            Instant startedAt, Instant completedAt, String artifactGenerationId, String graphGenerationId,
            Integer queuePosition, long timeInStateSeconds, List<Diagnostic> diagnostics,
            IndexingValidationSummary validationSummary) {
        this(jobId, projectRoot, state, requestedAt, startedAt, completedAt, artifactGenerationId, graphGenerationId,
                queuePosition, timeInStateSeconds, diagnostics, validationSummary, null);
    }

    public AsyncIndexJobState {
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    public AsyncIndexJobState withDiagnostics(List<Diagnostic> replacement) {
        return new AsyncIndexJobState(jobId, projectRoot, state, requestedAt, startedAt, completedAt,
                artifactGenerationId, graphGenerationId, queuePosition, timeInStateSeconds, replacement,
                validationSummary, startingPublicationEpoch);
    }

    public AsyncIndexJobState withQueuePosition(Integer replacement) {
        return new AsyncIndexJobState(jobId, projectRoot, state, requestedAt, startedAt, completedAt,
                artifactGenerationId, graphGenerationId, replacement, timeInStateSeconds, diagnostics,
                validationSummary, startingPublicationEpoch);
    }

    public AsyncIndexJobState withTimeInStateSeconds(long replacement) {
        return new AsyncIndexJobState(jobId, projectRoot, state, requestedAt, startedAt, completedAt,
                artifactGenerationId, graphGenerationId, queuePosition, Math.max(0, replacement), diagnostics,
                validationSummary, startingPublicationEpoch);
    }
}
