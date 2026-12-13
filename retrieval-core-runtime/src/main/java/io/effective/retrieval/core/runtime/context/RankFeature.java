package io.effective.retrieval.core.runtime.context;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Feature 180 (FR-040) — one per-feature scoring contribution for {@code rankEvidence}. {@code contribution}
 * is the integer basis-point amount the feature added to the resource's total (FR-020).
 *
 * <p>Feature 498 (ROADMAP #304) removed the {@code value} component: the only construction site passed the
 * contribution twice, so every entry carried the same number under two keys.
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record RankFeature(
        String feature,
        long contribution
) {
}
