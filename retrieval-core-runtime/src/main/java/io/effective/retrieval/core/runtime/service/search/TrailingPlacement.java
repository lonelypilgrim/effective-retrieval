package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 310 — {@code trailing}: the appendix after the ENTIRE lexical block. Feature 280's
 * behaviour, preserved deliberately.
 *
 * <p>Two jobs, both real:
 * <ul>
 *   <li><b>The A/B control arm.</b> A control that merely approximates the old system proves
 *       nothing; this one reproduces it exactly, so SC-008 can assert byte-identity.</li>
 *   <li><b>The escape hatch.</b> If reserved-budget placement regresses a consumer, one request
 *       parameter restores the previous ordering without a rollback.</li>
 * </ul>
 *
 * <p><b>Why re-anchoring changes nothing here.</b> {@link GraphExpansionReranker} already stamps
 * appendix row {@code i} with {@code lexical.size() + i + 1} — which IS that row's 1-based position
 * in {@code lexical ++ appendix}. Re-anchoring therefore recomputes the integers the pre-feature
 * build already served, so this strategy is byte-identical rather than merely equivalent. That
 * identity is what lets feature 310 leave {@code GraphExpansionReranker} completely untouched.
 *
 * <p>{@code maxResults} is ignored: this strategy has no window-relative behaviour, and no
 * parameters — which is why FR-015d requires the {@code offset}/{@code budget} report fields to be
 * ABSENT (not null) when it is active.
 */
public final class TrailingPlacement implements AppendixPlacementStrategy {

    /** The stable contract identifier. */
    public static final String NAME = "trailing";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<RankedResult> place(List<RankedResult> lexical, List<RankedResult> appendix,
            int maxResults) {
        List<RankedResult> lexicalRows = AppendixPlacementStrategy.orEmpty(lexical);
        List<RankedResult> appendixRows = AppendixPlacementStrategy.orEmpty(appendix);
        List<RankedResult> merged = new ArrayList<>(lexicalRows.size() + appendixRows.size());
        merged.addAll(lexicalRows);
        merged.addAll(appendixRows);
        return AppendixPlacementStrategy.reAnchor(merged);
    }
}
