package io.effective.retrieval.tests.eval;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;

/**
 * Feature 093 (FR-007 / D7): the harness "rank-feature logging" — a TEST-SOURCE offline emitter, NOT a
 * production payload obligation. Given a query and its ranked results, it emits one deterministic
 * per-row tab-separated feature record
 * {@code (query, id, rank, matchTier, exactIdMatch, confidence, score, matchedFields)} consuming only
 * existing {@link RankedResult} fields. Used by evaluation harnesses to log/diff ranking behavior
 * offline; it adds NO new scoring and surfaces NO raw float (the score is the already-normalized 0..1
 * value), mirroring the production {@code rankExplanation} signal.
 */
final class RankFeatureEmitter {

    static final String HEADER = "query\tid\trank\tmatchTier\texactIdMatch\tconfidence\tscore\tmatchedFields";

    private RankFeatureEmitter() {
    }

    /** Emit one feature row per result, in result order; deterministic for equal input. */
    static List<String> emit(String query, List<RankedResult> results) {
        return results.stream().map(r -> row(query, r)).toList();
    }

    private static String row(String query, RankedResult r) {
        return String.join("\t",
                query,
                r.id(),
                Integer.toString(r.rank()),
                r.matchPhase().name(),
                Boolean.toString(r.matchPhase() == MatchPhase.EXACT),
                r.confidence().name(),
                // normalized 0..1 score, formatted deterministically (no locale, no raw BM25 float).
                String.format(java.util.Locale.ROOT, "%.6f", r.score()),
                String.join(",", r.matchedFields()));
    }
}
