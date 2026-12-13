package io.effective.retrieval.core.api.model.claims;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 321 (FR-003): the batch envelope — what makes this a verification PHASE rather than a
 * capability an agent must remember to exercise one claim at a time.
 *
 * <p>The {@link #rollup} is the load-bearing field: it is what an agent, a hook, or a CI step reads
 * to decide "my answer contains a refuted statement, fix it before replying" without walking every
 * row. It always carries all six verdict keys, including zeros — a caller must never have to
 * distinguish "no refutations" from "the key is missing".
 *
 * @param results           one per submitted claim, in submitted order, duplicates preserved
 * @param rollup            per-verdict counts; all six keys always present
 * @param omittedCount      claims beyond the evaluation cap — exact, never a silent drop
 * @param vocabularyVersion the claim vocabulary this batch was evaluated under (FR-010)
 * @param freshness         the snapshot freshness state answered from (RC-004)
 * @param generationId      the snapshot generation answered from (RC-004)
 * @param diagnostics       batch-level diagnostics on the SUCCESS envelope, e.g. an empty index
 * @param caveat            mandatory; structural assertions only (FR-024)
 */
public record ClaimBatchResult(
        List<ClaimResult> results,
        Map<ClaimVerdict, Integer> rollup,
        int omittedCount,
        int vocabularyVersion,
        String freshness,
        String generationId,
        List<String> diagnostics,
        String caveat
) {

    /** FR-024: the surface answers structural assertions and nothing more. */
    public static final String MANDATORY_CAVEAT =
            "Structural assertions checked against the indexed graph only. This is not a statement "
                    + "about correctness, safety, or readiness to ship. A not-in-graph verdict on an "
                    + "open-posture relation means no such link was extracted - never that it does not "
                    + "occur in the program.";

    public ClaimBatchResult {
        results = List.copyOf(results == null ? List.of() : results);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        caveat = (caveat == null || caveat.isBlank()) ? MANDATORY_CAVEAT : caveat;
        if (omittedCount < 0) {
            throw new IllegalArgumentException("omittedCount must be >= 0: " + omittedCount);
        }
        rollup = completeRollup(rollup);
    }

    /** Every verdict key present, zeros included, in declaration order (deterministic). */
    private static Map<ClaimVerdict, Integer> completeRollup(Map<ClaimVerdict, Integer> given) {
        Map<ClaimVerdict, Integer> out = new LinkedHashMap<>();
        for (ClaimVerdict v : ClaimVerdict.values()) {
            out.put(v, given == null ? 0 : given.getOrDefault(v, 0));
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    /** Build the rollup from results. */
    public static Map<ClaimVerdict, Integer> rollupOf(List<ClaimResult> results) {
        Map<ClaimVerdict, Integer> counts = new LinkedHashMap<>();
        for (ClaimResult r : Objects.requireNonNull(results, "results")) {
            counts.merge(r.verdict(), 1, Integer::sum);
        }
        return counts;
    }

    /** True iff any claim in the batch was contradicted — the one-line answer for a verify phase. */
    public boolean hasRefutation() {
        return rollup.getOrDefault(ClaimVerdict.REFUTED, 0) > 0;
    }
}
