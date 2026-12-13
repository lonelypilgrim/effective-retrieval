package io.effective.retrieval.core.api.model.structure;

/**
 * Records that a limit was hit and content was omitted (never silently dropped,
 * §VI). {@code followupHandle} may be null when no deterministic continuation
 * applies (e.g. a hard response-size cap on the identity block).
 */
public record StructureTruncation(
        String scope,
        int limit,
        int returned,
        int omitted,
        StructureFollowup followupHandle
) {
}
