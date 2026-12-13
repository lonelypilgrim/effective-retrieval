package io.effective.retrieval.index.lucene;

/**
 * Feature 317 (FR-006) — one "did you mean" suggestion from
 * {@link LuceneArtifactSearch#resolveSymbolNearMisses}.
 *
 * <p>{@code distance} is <b>Damerau-Levenshtein with transpositions</b> (the metric Lucene's
 * {@code FuzzyQuery} accepts against), never plain Levenshtein. The two disagree on exactly the
 * typo class agents make most — a transposition costs 1 here and 2 under the plain metric used by
 * the CLI's {@code Suggestions} — so the field name alone is not self-documenting and the metric is
 * stated here rather than assumed.
 *
 * <p><b>Home note.</b> This lives beside {@link ResolveCandidate} in {@code retrieval-index-lucene}
 * rather than in {@code retrieval-core-runtime}: the dependency runs core-runtime → index-lucene
 * with no back edge, so a type in core-runtime could not be returned by a Lucene read. That mirrors
 * the shipped {@code ResolveCandidate} precedent exactly.
 *
 * @param name       the stored display name — what an agent can paste back into {@code resolve_symbol},
 *                   never the lowercased index term
 * @param distance   Damerau-Levenshtein edit distance from the queried name, 0..2
 * @param artifactId the resolved artifact id, so a follow-up needs no second resolve
 * @since 317
 */
public record NearMissCandidate(String name, int distance, String artifactId) {
}
