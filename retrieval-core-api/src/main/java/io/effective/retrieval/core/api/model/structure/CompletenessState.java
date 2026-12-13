package io.effective.retrieval.core.api.model.structure;

/**
 * Feature 339 (FR-005a) — the response-level completeness state carried by {@link CompletenessView}.
 *
 * <p>The three members are mutually exclusive and jointly cover the three cases in which a response
 * emits a completeness block at all (FR-004). A response that is non-empty AND uncut emits no block;
 * silence is the signal that the visible rows are the whole answer.
 *
 * <p><strong>{@link #BUDGET_PARTIAL} is deliberately NOT the same type as
 * {@code io.effective.retrieval.core.api.model.claims.ClaimVerdict#BUDGET_PARTIAL}</strong>, and the two
 * MUST NOT be imported across their roles. They share the wire token {@code "budget-partial"} because they
 * mean the same thing — a bound fired before a negative could be proven — at different scopes: that one is
 * a per-claim verdict scoped to {@code check_facts}, this one is a property of a whole response. Keeping
 * two same-named enums apart on purpose is already this repository's practice; see the note at
 * {@code model/claims/ClaimVerdict.java:9-11} on why the feature-215 review verdict was never merged into
 * the feature-321 one.
 */
public enum CompletenessState {

    /** No rows, and no bound fired. Whether the emptiness licenses a negative conclusion is what
     * {@link CompletenessView#posture()} answers. */
    EMPTY("empty"),

    /** Rows present, but a bound cut the result short. The visible rows are not the whole answer. */
    TRUNCATED("truncated"),

    /**
     * No rows AND a bound fired. Never an absence: the set was never enumerated, so this state proves
     * nothing about the program regardless of posture — a CLOSED relation cut short is still unproven.
     */
    BUDGET_PARTIAL("budget-partial");

    private final String token;

    CompletenessState(String token) {
        this.token = token;
    }

    /** The stable wire token. Serialized surfaces emit this, never {@link #name()}. */
    public String token() {
        return token;
    }
}
