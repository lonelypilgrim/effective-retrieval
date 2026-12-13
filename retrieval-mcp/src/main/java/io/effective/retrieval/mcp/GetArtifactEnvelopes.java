package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.contract.RetrievalError;
import io.effective.retrieval.core.api.contract.TruncationInfo;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 129: shared helper that classifies a {@code get_artifact} outcome and builds the
 * {@link RetrievalEnvelope}{@code <Artifact>}.
 *
 * <p>Both {@link McpRetrievalFacade#getArtifact} and
 * {@link io.effective.retrieval.cli.RetrievalCliFacade#get} delegate here so the error contract
 * is identical on both surfaces.</p>
 *
 * <h3>Outcome matrix (checked in this order)</h3>
 * <ol>
 *   <li>blank/null {@code artifactId} → {@code request.invalid_parameter}, retryable=false</li>
 *   <li>{@code status.artifactGenerationId()==null} (not indexed) → {@code generation.not_indexed},
 *       retryable=<em>indexingInProgress</em></li>
 *   <li>generation present but {@code artifact.isEmpty()} → {@code artifact.not_found}, retryable=false</li>
 *   <li>artifact present → error=null, result=artifact</li>
 * </ol>
 *
 * <p>The {@code generation} block on every error path is built from the REAL status (generationId +
 * freshness), NOT the hardcoded {@code freshness="FAILED"} that {@link RetrievalEnvelope#failure}
 * produces.</p>
 */
public final class GetArtifactEnvelopes {

    // Generic, project-agnostic hint text (FR-007).
    private static final Map<String, String> HINTS = Map.of(
            "request.invalid_parameter",
            "Provide a non-blank artifactId (use search_artifacts to find one).",
            "generation.not_indexed",
            "Index the project first (run index), then retry.",
            "artifact.not_found",
            "Run search_artifacts to find the correct ID, or reindex the project."
    );

    private GetArtifactEnvelopes() {
        // utility class
    }

    /**
     * Builds a {@link RetrievalEnvelope} for a {@code get_artifact} call.
     *
     * @param artifactId        the caller-supplied artifact ID (may be null or blank)
     * @param artifact          the lookup result from the retrieval service
     * @param status            the current {@link RetrievalStatus} (used for generation + freshness)
     * @param indexingInProgress true iff an async indexing job is actively running
     * @param diagnostics       diagnostics to include in the envelope (e.g. indexing-in-progress)
     * @return a fully-populated envelope — never null
     */
    public static RetrievalEnvelope<Artifact> build(
            String artifactId,
            Optional<Artifact> artifact,
            RetrievalStatus status,
            boolean indexingInProgress,
            List<Diagnostic> diagnostics
    ) {
        GenerationInfo generation = generationFrom(status);

        // (1) blank/null artifactId — checked FIRST
        if (artifactId == null || artifactId.isBlank()) {
            return errorEnvelope(generation, diagnostics,
                    error("request.invalid_parameter",
                            "The artifactId parameter is blank or null.",
                            false));
        }

        // (2) project not indexed (no generation available yet)
        if (status.artifactGenerationId() == null) {
            return errorEnvelope(generation, diagnostics,
                    error("generation.not_indexed",
                            "The project has not been indexed yet.",
                            indexingInProgress));
        }

        // (3) generation present but artifact absent
        if (artifact == null || artifact.isEmpty()) {
            return errorEnvelope(generation, diagnostics,
                    error("artifact.not_found",
                            "No artifact found with the given ID in the active index.",
                            false));
        }

        // (4) success
        return new RetrievalEnvelope<>(
                generation,
                diagnostics,
                false,
                TruncationInfo.none(),
                ResponseConfidenceCalculator.fromArtifact(artifact),
                artifact.get(),
                null);
    }

    // --- private helpers ---

    private static GenerationInfo generationFrom(RetrievalStatus status) {
        return new GenerationInfo(
                status.artifactGenerationId(),
                status.graphGenerationId(),
                status.freshness(),
                null,
                null);
    }

    private static RetrievalError error(String code, String message, boolean retryable) {
        return new RetrievalError(code, message, HINTS.get(code), retryable, Map.of());
    }

    private static RetrievalEnvelope<Artifact> errorEnvelope(
            GenerationInfo generation, List<Diagnostic> diagnostics, RetrievalError error) {
        return new RetrievalEnvelope<>(
                generation,
                diagnostics,
                false,
                TruncationInfo.none(),
                null,
                error);
    }
}
