package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import java.util.Objects;

/**
 * Feature 212 (RC1a): caller-tunable bounds for an {@code assemble_review_context} request.
 * Use {@link #defaults()} for the documented RC1 defaults (research D3):
 * hops=1, minConfidence=INFERRED, maxContextItems=50, maxResponseSize=32768, perSectionCap=25.
 *
 * @param include          requested section tokens; empty ⇒ the role's defaults apply
 * @param neighborhoodHops traversal radius for the neighborhood section (default 1)
 * @param minConfidence    items strictly below this rank are excluded (FR-021; default INFERRED)
 * @param maxContextItems  total item budget across sections (default 50)
 * @param maxResponseSize  soft byte bound (default 32768; clamped to [1024, 262144] by the service)
 * @param perSectionCap    per-section item cap (default 25)
 */
public record ReviewControls(
        List<String> include,
        int neighborhoodHops,
        Confidence minConfidence,
        int maxContextItems,
        int maxResponseSize,
        int perSectionCap) {

    /** Default soft response byte bound. */
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 32768;
    /** Default per-section item cap. */
    public static final int DEFAULT_PER_SECTION_CAP = 25;
    /** Default total item budget. */
    public static final int DEFAULT_MAX_CONTEXT_ITEMS = 50;
    /** Default neighborhood traversal radius. */
    public static final int DEFAULT_NEIGHBORHOOD_HOPS = 1;

    public ReviewControls {
        include = List.copyOf(include == null ? List.of() : include);
        minConfidence = Objects.requireNonNullElse(minConfidence, Confidence.INFERRED);
    }

    /** The documented RC1 defaults (research D3). */
    public static ReviewControls defaults() {
        return new ReviewControls(List.of(), DEFAULT_NEIGHBORHOOD_HOPS, Confidence.INFERRED,
                DEFAULT_MAX_CONTEXT_ITEMS, DEFAULT_MAX_RESPONSE_SIZE, DEFAULT_PER_SECTION_CAP);
    }
}
