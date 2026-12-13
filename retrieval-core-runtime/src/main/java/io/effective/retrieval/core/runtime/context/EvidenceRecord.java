package io.effective.retrieval.core.runtime.context;

/**
 * Feature 180 (FR-028) — a deduplicated, ref-addressable source location in {@code evidencePacket}.
 * {@code id} is {@code ev-<n>} (canonical first-encounter order; stable per input+generation). {@code
 * sourcePath} is project-root-relative; {@code lineStart}/{@code lineEnd} are 1-based; {@code producer} is
 * a stable id. {@code snippet} is present ONLY when {@code includeSourceSnippets=true} (FR-030).
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record EvidenceRecord(
        String id,
        String artifactId,
        String sourcePath,
        Integer lineStart,
        Integer lineEnd,
        String reason,
        String confidence,
        String producer,
        /* Feature 498 RC-002: omitted only when null — an empty snippet is still evidence content. */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String snippet,
        /**
         * Feature 338 (FR-009): the producer's declared locality, or {@code null} when the
         * constructing site stated none. Serializers omit the key entirely for {@code null} —
         * absence is not a claim, and a defaulted member would be one nobody made.
         */
        String precision
) {
}
