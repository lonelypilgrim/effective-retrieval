package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 369 (branch D1) — the one-directional grounding signal, emitted ONLY when none of a
 * query's distinctive tokens occurs as an artifact identifier in the served index.
 *
 * <p><strong>What it may say, and what it may never say.</strong> {@link #statement()} is a claim
 * about ER's own extraction at {@link #generationId()} and nothing else. It may never assert or
 * imply that the indexed program lacks a construct: a grounding absence is evidence about what was
 * extracted, and the signal is one-directional by construction — it can report that nothing in this
 * index carries these identifiers, and it can never report that they do not exist.
 *
 * <p><strong>{@code checkedTokens} is non-empty by construction.</strong> The emitting predicate is
 * <em>non-empty AND none resolves</em>. "Zero of zero resolved" is vacuously true, so a fire over an
 * empty set would be the signal asserting a lack while having examined no token at all.
 */
public record QueryGrounding(String generationId, List<String> checkedTokens, String statement) {

    public QueryGrounding {
        checkedTokens = List.copyOf(checkedTokens == null ? List.of() : checkedTokens);
        if (checkedTokens.isEmpty()) {
            throw new IllegalArgumentException(
                    "checkedTokens must be non-empty: a grounding signal over zero tokens would be a "
                            + "vacuous fire (FR-005)");
        }
    }

    /** The published sentence. Scoped to the index and the generation; never to the program. */
    public static QueryGrounding of(String generationId, List<String> checkedTokens) {
        return new QueryGrounding(generationId, checkedTokens,
                "None of these tokens occurs as an identifier of any artifact in this index at "
                        + "generation " + generationId + ". This is a fact about what was extracted, "
                        + "not about what the indexed program contains.");
    }
}
