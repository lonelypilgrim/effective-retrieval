package io.effective.retrieval.core.api.model.structural;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import java.util.Map;

/**
 * Feature 272 (E8) — the structural-search service result: the standard
 * {@code AgentNavigationResponse<RankedResult>} envelope PLUS the per-result {@code matchedAttributes}
 * sidecar keyed by artifact id (FR-024). The sidecar is the lowest-churn way to disclose match
 * provenance without widening the 18-component {@code RankedResult} record (a documented Increment-2
 * decision); the MCP/CLI surface (Increment 3) reads it alongside each row.
 *
 * <p>{@code RetrievalService.structuralSearch(...)} returns only the {@link #response()} envelope (the
 * thin-delegate contract); callers that need the disclosure (the surface + the engine tests) read this
 * outcome via {@code RetrievalService.structuralSearchOutcome(...)}.
 *
 * @param response          the bounded ranked envelope (only matched rows; deterministic order)
 * @param matchedAttributes artifact id -> the leaves that matched, in result order (never null)
 */
public record StructuralSearchOutcome(
        AgentNavigationResponse<RankedResult> response,
        Map<String, List<MatchedAttribute>> matchedAttributes
) {
    public StructuralSearchOutcome {
        if (response == null) {
            throw new IllegalArgumentException("response is required");
        }
        matchedAttributes = Map.copyOf(matchedAttributes == null ? Map.of() : matchedAttributes);
    }
}
