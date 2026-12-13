package io.effective.retrieval.core.runtime.recommendtests;

/**
 * Feature 152 — the EVIDENCE-KIND tier of a recommended test (NOT a confidence rank, NOT "tier1/2/3").
 *
 * <p>Order is by EVIDENCE SEMANTICS (FR-006, gate-1 I-2), NOT by confidence: {@link #CALL_EVIDENCE} (the
 * test body actually reaches the code via the 118 sibling join) ranks above {@link #CLASS_NAMING} (a
 * same-name {@code FooTest→Foo} HEURISTIC guess) above {@link #IMPACT_RADIUS} (a 1-hop reverse-dependency
 * caller). A naive confidence-rank reading would INVERT call-evidence vs class-naming (both are non-EXACT).
 * This mirrors {@code TestCoverageReadModel}'s own drop-naming-when-call-evidence-exists precedence.
 */
public enum Tier {
    CALL_EVIDENCE("call-evidence", 0),
    CLASS_NAMING("class-naming", 1),
    IMPACT_RADIUS("impact-radius", 2);

    private final String label;
    private final int order;

    Tier(String label, int order) {
        this.label = label;
        this.order = order;
    }

    /** The wire/evidence-kind label ({@code call-evidence}/{@code class-naming}/{@code impact-radius}). */
    public String label() {
        return label;
    }

    /** Evidence-semantics rank (0 strongest); the ordering used for the banner tier + ranking. */
    public int order() {
        return order;
    }

    /** Parse an evidence-kind label; throws on any unknown token (NEVER accepts "tier1/2/3" or a confidence). */
    public static Tier parse(String label) {
        if (label != null) {
            for (Tier tier : values()) {
                if (tier.label.equals(label)) {
                    return tier;
                }
            }
        }
        throw new IllegalArgumentException("unknown tier label: " + label);
    }

    /** The STRONGER (lower-order) of two tiers — the banner-tier rule (FR-008). */
    public static Tier strongest(Tier a, Tier b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.order <= b.order ? a : b;
    }
}
