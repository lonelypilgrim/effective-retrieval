package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 310 — {@code reserved-budget}: the default placement whenever graph or inheritance
 * expansion is on.
 *
 * <p>Serves the first {@code offset} lexical rows, then up to {@code budget} appendix rows, then the
 * rest of each block. The full served order (FR-015b) is exactly:
 *
 * <pre>{@code
 * L[0:effectiveOffset] ++ A[0:effectiveBudget] ++ L[effectiveOffset:] ++ A[effectiveBudget:]
 * }</pre>
 *
 * <p><b>Why position rather than score.</b> Both blocks carry scores normalized to {@code [0,1]}, so
 * a merged sort would compile and run. It would also assert something never established: that a
 * BM25-derived score and a {@code seedScore × edgeConfidence} product are on the same scale. Those
 * two numbers have never been calibrated against each other, and that is precisely why feature 280
 * made the graph rows an appendix instead of blending them. This strategy merges by POSITION and
 * makes no comparability claim — the maintainer's explicit choice at the specify gate.
 *
 * <p><b>FR-010 needs no branch.</b> When {@code |L| <= effectiveOffset}, {@code L[0:effectiveOffset]}
 * is all of {@code L} and {@code L[effectiveOffset:]} is empty, so the expression above collapses to
 * {@code L ++ A} — today's trailing order, for free. There is deliberately no {@code if} for the
 * no-op case: a special case is a thing that can disagree with the general rule, and an earlier
 * draft of the spec did exactly that.
 *
 * <p><b>The boundary is {@link #effectiveOffset(int)}, never {@link #OFFSET}.</b> Once
 * {@link #effectiveOffset(int)} has been reduced to fit a narrow window, a lexical block with
 * {@code effectiveOffset < |L| <= OFFSET} interleaves. Reading FR-010 against the configured value
 * is a real bug, caught by the plan gate and pinned by
 * {@code AppendixPlacementBoundsTest#boundaryIsTheEffectiveOffsetNotTheConfiguredOne}.
 */
public final class ReservedBudgetPlacement implements AppendixPlacementStrategy {

    /** The stable contract identifier. */
    public static final String NAME = "reserved-budget";

    /**
     * Lexical rows served before the reserved block (FR-015a). The two constants below are the
     * feature's ONLY tuning surface: they are deliberately not request parameters and not profile
     * settings, so MCP and CLI cannot diverge and the A/B has one arm per strategy rather than one
     * per parameter value.
     *
     * <p>Chosen against the default {@code maxResults = 20} so {@code OFFSET + BUDGET == 20} exactly
     * — the reserved block occupied the second half of the first page (rows 11–20 of 30 since feature 389 moved the search default; see {@code BUDGET}), and the top ten lexical rows
     * are never displaced from it.
     */
    public static final int OFFSET = 10;

    /** Window slots reserved for appendix rows (FR-015a). See {@link #OFFSET}. */
    public static final int BUDGET = 10;

    private final int offset;
    private final int budget;

    public ReservedBudgetPlacement() {
        this(OFFSET, BUDGET);
    }

    /**
     * Test seam: the two parameters are injectable so the FR-015c reduction and the
     * effective-vs-configured boundary can be exercised at values the shipped constants would never
     * reach, WITHOUT mutating static state. Production always uses {@link #ReservedBudgetPlacement()}.
     */
    ReservedBudgetPlacement(int offset, int budget) {
        if (offset < 0 || budget < 0) {
            throw new IllegalArgumentException("offset and budget must be non-negative");
        }
        this.offset = offset;
        this.budget = budget;
    }

    @Override
    public String name() {
        return NAME;
    }

    /**
     * FR-015c: slots reserved for appendix rows at this window width.
     * <p>Feature 389 moved the SEARCH default to 30 (the record default stays 20) while these constants stayed:
     * on a 30-row default page the reserved block is rows 11–20, a third of the page rather than the second
     * half. That posture was measured, not assumed — 389's live page-size arms ran the real server at each K.
     *
     * <p>At {@code maxResults == 1} a single slot cannot serve both blocks, so the budget is zero and
     * the lexical row keeps it (the appendix still takes that slot when the lexical block is empty,
     * via the permutation). Otherwise the budget is capped at {@code maxResults - 1}, which leaves at
     * least one window slot for lexical rows whenever one exists.
     */
    public int effectiveBudget(int maxResults) {
        if (maxResults <= 1) {
            return 0;
        }
        return Math.min(budget, maxResults - 1);
    }

    /**
     * FR-015c: lexical rows served before the reserved block at this window width.
     *
     * <p>Evaluated AFTER {@link #effectiveBudget(int)} — the offset absorbs the reduction first,
     * because reachability is the point of the feature and the budget is what delivers it.
     */
    public int effectiveOffset(int maxResults) {
        return Math.min(offset, Math.max(0, maxResults - effectiveBudget(maxResults)));
    }

    @Override
    public Map<String, Object> reportedParameters(int maxResults) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("offset", effectiveOffset(maxResults));
        parameters.put("budget", effectiveBudget(maxResults));
        return parameters;
    }

    @Override
    public String describePlacement(int maxResults) {
        return "GRAPH appendix placed by '" + NAME + "': up to " + effectiveBudget(maxResults)
                + " graph row(s) reserved after the first " + effectiveOffset(maxResults)
                + " lexical row(s).";
    }

    @Override
    public List<RankedResult> place(List<RankedResult> lexical, List<RankedResult> appendix,
            int maxResults) {
        List<RankedResult> lexicalRows = AppendixPlacementStrategy.orEmpty(lexical);
        List<RankedResult> appendixRows = AppendixPlacementStrategy.orEmpty(appendix);

        int cutLexical = Math.min(effectiveOffset(maxResults), lexicalRows.size());
        int cutAppendix = Math.min(effectiveBudget(maxResults), appendixRows.size());

        List<RankedResult> merged = new ArrayList<>(lexicalRows.size() + appendixRows.size());
        merged.addAll(lexicalRows.subList(0, cutLexical));
        merged.addAll(appendixRows.subList(0, cutAppendix));
        merged.addAll(lexicalRows.subList(cutLexical, lexicalRows.size()));
        merged.addAll(appendixRows.subList(cutAppendix, appendixRows.size()));
        return AppendixPlacementStrategy.reAnchor(merged);
    }
}
