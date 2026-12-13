package io.effective.retrieval.core.runtime.negative;

import java.util.Comparator;
import java.util.List;

/**
 * Feature 166 — the per-subject {@code negativeConstraints} block attached to a RESOLVED read response
 * ({@code describe_artifact_structure} / {@code assemble_fix_context}). ABSENT when the subject did not
 * resolve (R2/FR-017); PRESENT (possibly {@code clean:true}) otherwise.
 *
 * <p><b>Invariants</b>: {@code clean == (constraints.isEmpty() && !truncated)} (FR-011); lists copied
 * immutably; the canonical constructor is the SOLE constructor — NO defaulting overload (155 crossModule-reset
 * lesson). {@code omittedCount} counts omitted CONSTRAINTS only, never evidence rows (R7/I4).
 *
 * @param clean          true iff {@code constraints} empty AND not truncated (present even when clean, FR-011)
 * @param constraints    deterministically ordered (R4), capped at 50 (FR-013)
 * @param truncated      true when constraints were omitted by the 50-cap
 * @param omittedCount   omitted CONSTRAINTS only (never evidence rows; R7/I4)
 * @param followupHandle deterministic resume handle; null when not truncated
 * @param configWarnings CLOSED config-diagnostic codes ({@link NegativeConstraintCodes}); empty on valid/absent
 */
public record NegativeConstraintsBlock(
        boolean clean,
        List<NegativeConstraint> constraints,
        boolean truncated,
        int omittedCount,
        String followupHandle,
        List<String> configWarnings
) {

    /**
     * Deterministic constraint order (R4/FR-012): severity ({@code DO_NOT} before {@code ADVISORY}), then
     * {@code code} ascending, then the full sorted evidence-id tuple ascending. No map/set iteration order
     * leaks into output. The evidence-id-tuple tie-break breaks ties even when two constraints share a code
     * and a primary-evidence id.
     */
    public static final Comparator<NegativeConstraint> ORDER =
            Comparator.<NegativeConstraint>comparingInt(c -> c.severity().ordinal())
                    .thenComparing(NegativeConstraint::code)
                    .thenComparing(NegativeConstraint::evidenceIdTuple,
                            NegativeConstraintsBlock::compareTuples);

    public NegativeConstraintsBlock {
        constraints = constraints == null ? List.of() : List.copyOf(constraints);
        configWarnings = configWarnings == null ? List.of() : List.copyOf(configWarnings);
        if (omittedCount < 0) {
            throw new IllegalArgumentException("omittedCount must be >= 0");
        }
        if (truncated != (omittedCount > 0)) {
            throw new IllegalArgumentException("truncated must equal (omittedCount > 0)");
        }
        boolean expectedClean = constraints.isEmpty() && !truncated;
        if (clean != expectedClean) {
            throw new IllegalArgumentException(
                    "clean must equal (constraints.isEmpty() && !truncated); was " + clean
                            + " but expected " + expectedClean);
        }
        if (truncated && (followupHandle == null || followupHandle.isBlank())) {
            throw new IllegalArgumentException("a truncated block requires a non-blank followupHandle");
        }
        if (!truncated && followupHandle != null) {
            throw new IllegalArgumentException("a non-truncated block must have a null followupHandle");
        }
    }

    /** A clean, present block (no hazards). */
    public static NegativeConstraintsBlock clean(List<String> configWarnings) {
        return new NegativeConstraintsBlock(true, List.of(), false, 0, null, configWarnings);
    }

    private static int compareTuples(List<String> a, List<String> b) {
        int n = Math.min(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            int cmp = a.get(i).compareTo(b.get(i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.size(), b.size());
    }
}
