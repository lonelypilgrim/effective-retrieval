package io.effective.retrieval.core.api.model.claims;

import java.util.Locale;
import java.util.Optional;

/**
 * Feature 321 (FR-011): the outcome of one fact claim. Six values, exactly one per claim.
 *
 * <p>This supersedes feature 215's three-value {@code review.ClaimVerdict} on the new surface. The
 * review packet keeps the old enum on its wire via {@code LegacyClaimCheckAdapter} (FR-022a); the
 * two are deliberately NOT merged.
 *
 * <p><strong>The distinctions that carry the safety property:</strong>
 * <ul>
 *   <li>{@link #REFUTED} vs {@link #NOT_IN_GRAPH} — a refutation needs a POSITIVE witness that
 *       contradicts the claim. Absence of a witness is never a refutation. Collapsing these two into
 *       a single "no" is the false-confidence generator this feature exists to avoid.</li>
 *   <li>{@link #SUBJECT_NOT_FOUND} vs {@link #NOT_REPRESENTABLE} — "the thing you named is not in
 *       this index" is an actionable answer; "the graph cannot decide this property" is a dead end.
 *       The measured gate found 10 of 47 real agent claims were the former and ZERO the latter;
 *       folding them together drops the decisive rate from 83.0% to 61.7%.</li>
 *   <li>{@link #BUDGET_PARTIAL} — a bounded search that stopped early is UNKNOWN, never negative.</li>
 * </ul>
 *
 * <p>Wire tokens are fixed here, once, and used identically by every surface (FR-011).
 */
public enum ClaimVerdict {

    /** A witness in the graph satisfies the claim. */
    CONFIRMED("confirmed"),

    /** A positive witness in the graph CONTRADICTS the claim. Never emitted for mere absence. */
    REFUTED("refuted"),

    /**
     * The relevant set was enumerated to closure and the asserted fact was not in it. ALWAYS carries
     * a {@link NegativeClaimPosture}; no other verdict does.
     */
    NOT_IN_GRAPH("not-in-graph"),

    /** A reference in the claim resolves to no artifact at all. */
    SUBJECT_NOT_FOUND("subject-not-found"),

    /** Every reference resolves, but the graph carries no signal capable of deciding the property. */
    NOT_REPRESENTABLE("not-representable"),

    /** A bounded search stopped before closure. UNKNOWN — never reported as a negative. */
    BUDGET_PARTIAL("budget-partial");

    private final String token;

    ClaimVerdict(String token) {
        this.token = token;
    }

    /** The stable kebab-case wire token. */
    public String token() {
        return token;
    }

    /** True iff this verdict must carry a negative-claim posture (FR-013). */
    public boolean requiresPosture() {
        return this == NOT_IN_GRAPH;
    }

    /**
     * True iff the verdict settles the claim for an agent. {@link #SUBJECT_NOT_FOUND} counts:
     * "what you named is not in this index" is a decisive, actionable answer, and treating it as
     * undecided is what cost 21 points of decisive rate in the measured gate.
     */
    public boolean isDecisive() {
        return this == CONFIRMED || this == REFUTED || this == SUBJECT_NOT_FOUND;
    }

    public static Optional<ClaimVerdict> fromToken(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.trim().toLowerCase(Locale.ROOT);
        for (ClaimVerdict v : values()) {
            if (v.token.equals(normalized)) {
                return Optional.of(v);
            }
        }
        return Optional.empty();
    }
}
