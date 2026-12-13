package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;

/**
 * Feature 364 (ROADMAP #90) — whether the GRAPH appendix is taken FROM the caller's requested result
 * size or ADDED to it.
 *
 * <p>Before this seam existed there was one answer, written inline as
 * {@code min(merged.size(), offset + maxResults)}: the appendix was carved out of the window, so
 * turning expansion on cost the caller rows the expansion-off posture would have served. Measured on
 * the committed roster at the pinned corpus, that lost <b>6</b> ground-truth labels, and <b>5 of the
 * 6 were invisible to every count-based metric</b> because the hit count rose while gold was evicted.
 *
 * <p><b>This is not the seam ROADMAP #90 predicted.</b> That row named the appendix's
 * {@code MAX_INJECTED} cap arbitrating candidates. A pre-spec re-measurement refuted it: the appendix
 * never reorders the lexical block (an order-preserving prefix on 76 of 76 queries) and never drops a
 * candidate here — it takes <i>slots</i>. So the fix is not an arbitration rule and involves no
 * trade-off: serving the expansion-off window plus the placed appendix rows loses nothing at any
 * depth while keeping every gain.
 *
 * <p><b>Orthogonal to {@link AppendixPlacementStrategy}.</b> Placement decides the merged ORDER;
 * this decides where that order is CUT. Every combination is valid, and a caller never has to
 * surrender an ordering rule to obtain monotonicity. That is also why this is a separate control
 * rather than a third placement name.
 *
 * <p><b>Contract</b> (contracts/appendix-window.md). W1-W5 are asserted for the two shipped windows
 * by {@code AppendixWindowCutTest}; there is deliberately no per-implementation contract test, because
 * the invariants below are RELATIVE (they compare a window against {@link ReservedWindow}) and a
 * registered third window is free to be neither — {@code AppendixWindowsRegistryTest} registers one
 * that serves everything, which satisfies none of W1-W4 and is correct:
 * <ol>
 *   <li><b>W1 prefix</b> — {@code additive.cut >= reserved.cut}, and the rows before
 *       {@code reserved.cut} are identical. A consumer that truncates at {@code maxResults} observes
 *       no change at all.</li>
 *   <li><b>W2 bound</b> — {@code additive.cut - reserved.cut} equals the number of appendix rows in
 *       the additive page, so the extension is bounded by
 *       {@link GraphExpansionReranker#MAX_INJECTED}, plus the rows feature 473 promoted out of the lexical
 *       block (at most {@code effectiveBudget}, each one a row the lexical block no longer holds).</li>
 *   <li><b>W3 inert</b> — with no appendix row before {@code reserved.cut}, the two cuts are
 *       equal.</li>
 *   <li><b>W4 exhaustion</b> — when the merged list ends first, both cut at its end. This is an
 *       honest full page, NOT a failed guarantee.</li>
 *   <li><b>W5 determinism</b> — a pure function of the phases, the offset and the size. No clock, no
 *       randomness, no hash-iteration order.</li>
 * </ol>
 */
public interface AppendixWindow {

    /**
     * The stable contract identifier — {@code reserved}, {@code additive}. Requests, goldens and A/B
     * arm definitions key off this string, so it is public contract and not a display name.
     */
    String name();

    /**
     * The exclusive end index of the page that starts at {@code offset}.
     *
     * <p>{@code merged} is the FULL served order a placement strategy produced, never a page.
     * {@code offset} is the page's start, taken from the cursor — it is a parameter and not zero,
     * because a cut that assumed page one would satisfy W1-W5 and still skip or duplicate rows on
     * page two.
     */
    int cut(List<RankedResult> merged, int offset, int maxResults);

    /** True when the row does not count toward {@code maxResults} — i.e. it is an appendix row. */
    static boolean isAppendix(RankedResult row) {
        // Every appendix row is stamped GRAPH by GraphExpansionReranker, and no lexical row can carry
        // that phase (lexical rows are EXACT/PROBE/CONTENT/BM25). Pinned by an executable assertion
        // rather than left as an observation, because the cut and the lexical-prefix property read
        // the same discriminator and would go wrong together.
        return row != null && row.matchPhase() == MatchPhase.GRAPH;
    }

    /** Null-safe empty view, mirroring {@link AppendixPlacementStrategy#orEmpty}. */
    static List<RankedResult> orEmpty(List<RankedResult> rows) {
        return rows == null ? List.of() : rows;
    }
}
