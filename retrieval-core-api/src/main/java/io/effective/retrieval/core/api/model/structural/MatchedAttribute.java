package io.effective.retrieval.core.api.model.structural;

import java.util.List;

/**
 * Feature 272 (E8, FR-024) — the per-result disclosure of which structural leaf matched, the concrete
 * value(s) that matched, and (for a MULTI attribute) the any-match flag (FR-005). Carried in the
 * response sidecar keyed by artifact id (see {@code StructuralSearchService}); the lowest-churn way to
 * disclose match provenance without widening the 18-component {@code RankedResult} record.
 *
 * @param key           the matched leaf key ({@code kind} or a declared attribute)
 * @param matchedValues the concrete stored value(s) that matched the glob (sorted, deterministic)
 * @param anyMatch      {@code true} when the attribute is MULTI (match = "has A value matching"), per FR-005
 */
public record MatchedAttribute(String key, List<String> matchedValues, boolean anyMatch) {
    public MatchedAttribute {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("matched attribute key is required");
        }
        key = key.trim();
        matchedValues = List.copyOf(matchedValues == null ? List.of() : matchedValues);
    }
}
