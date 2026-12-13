package io.effective.retrieval.core.api.model.claims;

import java.util.Objects;

/**
 * Feature 321 (FR-017): a reference named by a claim, plus the disclosure that makes an ambiguous
 * resolution honest.
 *
 * <p><strong>Why the response side exists.</strong> When {@code ref} resolves to more than one
 * artifact, the claim is evaluated <em>existentially</em>: CONFIRMED if any candidate combination
 * satisfies it, and a negative only when EVERY combination is negative. That is a knowing departure
 * from {@code TargetResolver}'s "NEVER an auto-pick on a score tie", and it is justified by
 * measurement rather than taste — on the pinned 47-claim corpus, 20 claims carry an ambiguous
 * reference, and strict refusal scores 48.9% decisive against existential's 83.0%, below the bar the
 * feature's own gate set. For a kind assertion the ambiguity is <em>intrinsic</em>: the asserted kind
 * cannot disambiguate the subject without begging the question.
 *
 * <p>What makes it safe is not the argument, it is the disclosure: {@link #resolution} and
 * {@link #candidatesTotal} are always echoed, and {@link #resolvedId} names the candidate that
 * actually witnessed a positive. The caller can always see what was matched and narrow with
 * {@link #kind}.
 *
 * @param ref             caller-supplied name, qualified name, or artifact id
 * @param kind            optional kind hint; narrows resolution at the caller's option
 * @param resolution      response-side: how {@code ref} resolved
 * @param candidatesTotal response-side: candidate count. Capped by the resolver's search window, so
 *                        a value equal to that window means "at least this many", not exactly this
 *                        many — the same documented bound {@code TargetResolver.SEARCH_WINDOW}
 *                        already carries
 * @param resolvedId      response-side: the witnessing artifact id, or {@code null} when unresolved
 */
public record ClaimReference(
        String ref,
        String kind,
        Resolution resolution,
        int candidatesTotal,
        String resolvedId
) {

    /** How a reference resolved. Mirrors the shipped review-target vocabulary rather than adding one. */
    public enum Resolution {
        /** Exactly one exact (id or fully-qualified) match. */
        EXACT,
        /** Exactly one match, by simple name rather than an exact identifier. */
        INFERRED,
        /** More than one candidate — evaluated existentially, with the count disclosed. */
        AMBIGUOUS,
        /** No candidate at all. Drives {@link ClaimVerdict#SUBJECT_NOT_FOUND}. */
        UNRESOLVED
    }

    public ClaimReference {
        ref = Objects.requireNonNull(ref, "ref").trim();
        if (ref.isEmpty()) {
            throw new IllegalArgumentException("claim reference 'ref' must not be blank");
        }
        kind = (kind == null || kind.isBlank()) ? null : kind.trim();
        if (candidatesTotal < 0) {
            throw new IllegalArgumentException("candidatesTotal must be >= 0: " + candidatesTotal);
        }
    }

    /** An input-side reference, before resolution. */
    public static ClaimReference of(String ref) {
        return new ClaimReference(ref, null, null, 0, null);
    }

    /** An input-side reference with a caller kind hint. */
    public static ClaimReference of(String ref, String kind) {
        return new ClaimReference(ref, kind, null, 0, null);
    }

    /** This reference with its resolution disclosure filled in. */
    public ClaimReference resolvedAs(Resolution res, int total, String id) {
        return new ClaimReference(ref, kind, res, total, id);
    }

    /** True iff at least one candidate matched. */
    public boolean isResolved() {
        return resolution != null && resolution != Resolution.UNRESOLVED;
    }
}
