package io.effective.retrieval.core.api.contract;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import java.util.List;

public record RetrievalEnvelope<T>(
        GenerationInfo generation,
        List<Diagnostic> diagnostics,
        boolean truncated,
        TruncationInfo truncation,
        ResponseConfidence responseConfidence,
        T result,
        RetrievalError error
) {
    public RetrievalEnvelope {
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        truncation = truncation == null ? TruncationInfo.none() : truncation;
        responseConfidence = responseConfidence == null ? ResponseConfidence.neutral() : responseConfidence;
    }

    public RetrievalEnvelope(
            GenerationInfo generation,
            List<Diagnostic> diagnostics,
            boolean truncated,
            TruncationInfo truncation,
            T result,
            RetrievalError error
    ) {
        this(generation, diagnostics, truncated, truncation, ResponseConfidence.neutral(), result, error);
    }

    public static <T> RetrievalEnvelope<T> success(String artifactGenerationId, String graphGenerationId, String freshness, T result) {
        return new RetrievalEnvelope<>(
                new GenerationInfo(artifactGenerationId, graphGenerationId, freshness, null, null),
                List.of(), false, TruncationInfo.none(), ResponseConfidence.neutral(), result, null);
    }

    public static <T> RetrievalEnvelope<T> success(
            String artifactGenerationId,
            String graphGenerationId,
            String freshness,
            T result,
            ResponseConfidence responseConfidence
    ) {
        return new RetrievalEnvelope<>(
                new GenerationInfo(artifactGenerationId, graphGenerationId, freshness, null, null),
                List.of(), false, TruncationInfo.none(), responseConfidence, result, null);
    }

    public static <T> RetrievalEnvelope<T> failure(String code, String message) {
        return new RetrievalEnvelope<>(new GenerationInfo(null, null, "FAILED", null, null),
                List.of(), false, TruncationInfo.none(), ResponseConfidence.neutral(), null,
                new RetrievalError(code, message, null, false, java.util.Map.of()));
    }
}
