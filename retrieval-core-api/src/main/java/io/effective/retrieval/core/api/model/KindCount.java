package io.effective.retrieval.core.api.model;

/**
 * Feature 229 — one {@code kind → count} entry in the impacted-set kind histogram
 * ({@link ImpactResult#impactedKindHistogram()}).
 *
 * <p>{@code kind} is an artifact kind string (e.g. {@code java.method}, {@code config.property}).
 * {@code count} is the exact number of impacted artifacts of that kind in the FULL pre-pagination
 * impacted set (always {@code >= 1} — entries are emitted only for kinds actually present).
 *
 * <p>{@code KindCount} defines no natural order; the enclosing list is pre-sorted by the histogram
 * builder (count DESC, then kind ASC).
 *
 * <p>Deliberately distinct from {@link io.effective.retrieval.core.api.model.cluster.KindCount}: this
 * type is validated (kind non-blank, count {@code >= 1}) and scoped to the impact result; the cluster
 * one is a separate unvalidated {@code {kind, count}} pair. Do not dedupe them.
 */
public record KindCount(String kind, int count) {
    public KindCount {
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("kind is required");
        }
        kind = kind.trim();
        if (count < 1) {
            throw new IllegalArgumentException("count must be positive");
        }
    }
}
