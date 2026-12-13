package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Feature 473 (plan D2, contract {@code appendix-lexical-dedup.md} rule 4): which single copy of an
 * artifact is served when it is both a graph neighbour and a lexical row beyond the protected window.
 *
 * <p>A <b>membership</b> decision by position, never a score comparison: a BM25 score and a
 * {@code seedScore × edgeConfidence} product have never been calibrated against each other (feature 310).
 *
 * <p>Walking the windowed appendix in order and building {@code kept}:
 * <ul>
 *   <li>a row with no lexical copy is kept;</li>
 *   <li>a row with a lexical copy is <b>promoted</b> (kept, and its id recorded so the caller removes the
 *       lexical copy) when {@code |kept| < budget} and it survives the request's post-filters;</li>
 *   <li>otherwise it is dropped and the lexical copy stays, so a row never moves later than it is served
 *       today (FR-003).</li>
 * </ul>
 *
 * <p>{@code |kept|} is the row's position in the FINAL appendix, which is exactly where
 * {@link ReservedBudgetPlacement#place} cuts at {@code effectiveBudget}. A promotion requires BOTH copies
 * to survive the post-placement removal pass ({@code keep}): promoting a GRAPH row that pass would remove
 * would erase the artifact (FR-002b), and promoting one whose lexical copy it would remove would add an
 * artifact the request never served. A promotion only moves an artifact; it never changes which artifacts
 * are served.
 */
public final class AppendixLexicalPromotion {

    private AppendixLexicalPromotion() {
    }

    /**
     * @param appendix    the windowed appendix, in selection order
     * @param lexicalById every lexical row by artifact id (the protected window's rows never reach the
     *                    appendix, so in practice this matches only off-window copies)
     * @param budget      {@code effectiveBudget(maxResults)} of the active placement; 0 promotes nothing
     * @param keep        the request's {@code phaseFilter}/{@code minConfidence} removal predicate, applied
     *                    to the GRAPH row AND to its lexical copy
     */
    public static Result resolve(List<RankedResult> appendix, Map<String, RankedResult> lexicalById, int budget,
            Predicate<RankedResult> keep) {
        Objects.requireNonNull(appendix, "appendix");
        Objects.requireNonNull(lexicalById, "lexicalById");
        Objects.requireNonNull(keep, "keep");
        if (budget < 0) {
            throw new IllegalArgumentException("budget must be non-negative: " + budget);
        }
        List<RankedResult> kept = new ArrayList<>(appendix.size());
        Set<String> promoted = new LinkedHashSet<>();
        for (RankedResult row : appendix) {
            RankedResult lexicalCopy = lexicalById.get(row.artifactId());
            if (lexicalCopy == null) {
                kept.add(row);
            } else if (kept.size() < budget && keep.test(row) && keep.test(lexicalCopy)) {
                kept.add(row);
                promoted.add(row.artifactId());
            }
            // else: dropped; the lexical copy keeps its position (FR-003).
        }
        return new Result(Collections.unmodifiableList(kept), Collections.unmodifiableSet(promoted));
    }

    /**
     * @param appendix    the appendix to place
     * @param promotedIds ids kept as GRAPH rows whose lexical copies the caller must remove. Empty means
     *                    no effect: the caller serves the control appendix instead (US3-3).
     */
    public record Result(List<RankedResult> appendix, Set<String> promotedIds) {
    }
}
