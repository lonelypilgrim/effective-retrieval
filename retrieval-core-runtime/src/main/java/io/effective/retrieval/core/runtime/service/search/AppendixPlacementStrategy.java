package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 310 — where the GRAPH appendix sits in the served result order.
 *
 * <p>Before this seam existed, the answer was decided in two places and chosen by neither:
 * {@link GraphExpansionReranker} stamped appendix row {@code i} with {@code lexical.size() + i + 1},
 * and {@code RetrievalService} concatenated the two blocks. Against the default 20-row window that
 * put {@code moat-07}'s correct, EXACT-confidence, proof-carrying callers at ranks 175-179, and left
 * <b>23 of 55</b> moat rows unable to show an appendix-driven improvement at K=25 at all — capping
 * what features 280, 293, 299 and 309 could ever demonstrate, and making a null A/B on any of them
 * <i>uninformative rather than negative</i> (ROADMAP #89).
 *
 * <p>A strategy is a PURE FUNCTION over two already-produced blocks. It decides position and nothing
 * else: which neighbours exist, their scores, their confidence, their explanations and their
 * evidence are {@link GraphExpansionReranker}'s, untouched. The tie-break inside the appendix
 * (ROADMAP #91) and the set-monotonicity property (#90) are deliberately NOT this seam's business.
 *
 * <p><b>Contract</b> (contracts/placement-strategy.md, enforced for every implementation by
 * {@code AppendixPlacementContractTest}):
 * <ol>
 *   <li><b>P1 permutation</b> — the returned multiset of artifactIds equals {@code lexical ++
 *       appendix}. A strategy that filters is not a placement strategy.</li>
 *   <li><b>P2 row identity</b> — each returned row differs from its input ONLY in {@code rank}.</li>
 *   <li><b>P3 contiguity</b> — ranks are exactly {@code 1..n}; cursor offsets index into this
 *       list, so a gap or duplicate corrupts pagination.</li>
 *   <li><b>P4 determinism</b> — a pure function of the arguments; no clock, no randomness, no
 *       hash-iteration order.</li>
 *   <li><b>P5 intra-block order</b> — the relative order WITHIN each block is never changed.</li>
 *   <li><b>P6 degenerate inputs</b> — null blocks are treated as empty rather than throwing.</li>
 * </ol>
 */
public interface AppendixPlacementStrategy {

    /**
     * The stable contract identifier — {@code reserved-budget}, {@code trailing}. Requests, goldens
     * and A/B arm definitions all key off this string, so it is part of the public contract and not
     * a display name.
     */
    String name();

    /**
     * Merge the lexical block and the GRAPH appendix into the FULL served order (not a page), with
     * ranks re-anchored contiguously from 1.
     *
     * @param lexical    the user-visible post-suppression lexical rows, in their existing order
     * @param appendix   the bounded, confidence-ranked GRAPH rows, in their existing canonical order
     * @param maxResults the response window width — the boundary that makes position consequential.
     *                   Strategies that do not care about the window (e.g. {@code trailing}) ignore it.
     * @return the full served order; never null
     */
    List<RankedResult> place(List<RankedResult> lexical, List<RankedResult> appendix, int maxResults);

    /**
     * Feature 310 (FR-015d): the strategy's own effective parameters, for the response report.
     *
     * <p>Empty by default, which is the honest answer for a strategy with no parameters — under
     * {@code trailing} the {@code offset}/{@code budget} keys are ABSENT rather than null, because
     * emitting placeholders would invite a golden to assert them.
     *
     * <p>Lives here rather than as an {@code instanceof} ladder in the service so that a new strategy
     * with its own parameters reports them without the service having to learn about it.
     */
    default Map<String, Object> reportedParameters(int maxResults) {
        return Map.of();
    }

    /** A one-line human-readable account of what this strategy did, for the refinement hint. */
    default String describePlacement(int maxResults) {
        return "GRAPH appendix placed by '" + name() + "'.";
    }

    /**
     * Re-anchor ranks to {@code 1..n} (P3). Shared rather than reimplemented per strategy so a new
     * strategy cannot get contiguity subtly wrong — the one invariant whose violation shows up as a
     * pagination bug rather than a wrong order.
     */
    static List<RankedResult> reAnchor(List<RankedResult> rows) {
        List<RankedResult> reAnchored = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            reAnchored.add(rows.get(i).withRank(i + 1));
        }
        return reAnchored;
    }

    /** Null-safe view of a block (P6). */
    static List<RankedResult> orEmpty(List<RankedResult> rows) {
        return rows == null ? List.of() : rows;
    }
}
