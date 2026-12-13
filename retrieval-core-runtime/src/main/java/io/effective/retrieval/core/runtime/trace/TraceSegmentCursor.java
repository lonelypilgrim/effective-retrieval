package io.effective.retrieval.core.runtime.trace;

/**
 * Feature 169 — the decoded segment-aware cursor triple {@code {segment, offset, generationId}}.
 * {@code segment} is the ordinal of the active result segment (entrypoint: candidates → downstreamCalls
 * → tables → tests; table: statementReadersWriters → entityRepositoryMappers → tests); {@code offset}
 * is the next index within that segment.
 */
public record TraceSegmentCursor(int segment, int offset, String generationId) {
    public TraceSegmentCursor {
        if (segment < 0) {
            throw new IllegalArgumentException("segment must be non-negative");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be non-negative");
        }
        if (generationId == null || generationId.isBlank()) {
            throw new IllegalArgumentException("generationId is required");
        }
        generationId = generationId.trim();
    }
}
