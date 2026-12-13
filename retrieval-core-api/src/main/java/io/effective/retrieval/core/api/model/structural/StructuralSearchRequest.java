package io.effective.retrieval.core.api.model.structural;

import io.effective.retrieval.core.api.model.DetailLevel;
import java.util.Objects;

/**
 * Feature 272 (E5) — the {@code structural_search} request: the root {@link StructuralPredicate} plus
 * the bounded-surface controls (Principle VI). Defaults mirror the published JSON schema
 * ({@code structural_search.schema.json}): {@code maxResults}=50, {@code maxResponseSize}=32768,
 * {@code detailLevel}=STANDARD, {@code responseFormat}="json".
 *
 * @param match          the root predicate (required; never null)
 * @param maxResults     row cap (≥1; excess truncated with omitted-count + cursor)
 * @param maxResponseSize serialized-byte cap (≥1024; truncation reported, never silent)
 * @param cursor         opaque resumable cursor from a prior response, or {@code null}
 * @param detailLevel    response detail level (defaults STANDARD)
 * @param responseFormat "json"/"markdown"/"plain" (defaults "json"; renderers are Increment 3)
 */
public record StructuralSearchRequest(
        StructuralPredicate match,
        int maxResults,
        int maxResponseSize,
        String cursor,
        DetailLevel detailLevel,
        String responseFormat
) {
    /** The schema default row cap. */
    public static final int DEFAULT_MAX_RESULTS = 50;
    /** The schema default serialized-byte cap. */
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 32768;
    /** The schema minimum serialized-byte cap. */
    public static final int MIN_MAX_RESPONSE_SIZE = 1024;

    public StructuralSearchRequest {
        Objects.requireNonNull(match, "match predicate is required");
        if (maxResults < 1) {
            throw new IllegalArgumentException("maxResults must be at least 1");
        }
        if (maxResponseSize < MIN_MAX_RESPONSE_SIZE) {
            throw new IllegalArgumentException("maxResponseSize must be at least " + MIN_MAX_RESPONSE_SIZE);
        }
        cursor = cursor == null || cursor.isBlank() ? null : cursor.trim();
        detailLevel = detailLevel == null ? DetailLevel.STANDARD : detailLevel;
        responseFormat = responseFormat == null || responseFormat.isBlank() ? "json" : responseFormat.trim();
    }

    /** Convenience constructor: only the predicate, all controls defaulted. */
    public StructuralSearchRequest(StructuralPredicate match) {
        this(match, DEFAULT_MAX_RESULTS, DEFAULT_MAX_RESPONSE_SIZE, null, DetailLevel.STANDARD, "json");
    }

    /** Convenience constructor: predicate + maxResults, other controls defaulted. */
    public StructuralSearchRequest(StructuralPredicate match, int maxResults) {
        this(match, maxResults, DEFAULT_MAX_RESPONSE_SIZE, null, DetailLevel.STANDARD, "json");
    }

    /** Convenience constructor: predicate + maxResults + cursor (the pagination test path). */
    public StructuralSearchRequest(StructuralPredicate match, int maxResults, String cursor) {
        this(match, maxResults, DEFAULT_MAX_RESPONSE_SIZE, cursor, DetailLevel.STANDARD, "json");
    }
}
