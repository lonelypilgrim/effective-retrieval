package io.effective.retrieval.core.runtime.fixcontext;

/**
 * Feature 168 (D6) — the optional advisory shaping hint for {@code assemble_fix_context} under a token budget.
 *
 * <p>Re-orders ONLY the Tier-2+ OPTIONAL section inclusion order under budget contention (e.g. {@code ADD_TEST}
 * lifts the extended-tests/coverage-gap section above callees); it NEVER alters the mandatory tier and NEVER
 * invents facts. Parsed leniently: unknown/blank/null → {@link #NEUTRAL} (no error), since {@code intent} is a
 * pure tie-order preference, not a request-shape constraint.
 */
public enum Intent {
    /** Bias toward callees/risk — the default when a behavior change is the goal. */
    MODIFY_BEHAVIOR("modify-behavior"),
    /** Bias toward callers/do-not-touch — a rename's blast radius. */
    RENAME("rename"),
    /** Bias toward the reconciled test view (extended tests + coverage gaps). */
    ADD_TEST("add-test"),
    /** Bias toward the risk + uncertainty blocks. */
    ASSESS_RISK("assess-risk"),
    /** No re-weighting — the fixed tier-ladder order. */
    NEUTRAL("neutral");

    private final String label;

    Intent(String label) {
        this.label = label;
    }

    /** The wire label ({@code modify-behavior}/{@code rename}/{@code add-test}/{@code assess-risk}/{@code neutral}). */
    public String label() {
        return label;
    }

    /**
     * Lenient parse: a known label (case-insensitive) → that {@link Intent}; unknown/blank/null → {@link #NEUTRAL}
     * (NEVER throws). {@code intent} is advisory; an unrecognized value is treated as no preference.
     */
    public static Intent parse(String value) {
        if (value == null || value.isBlank()) {
            return NEUTRAL;
        }
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        for (Intent intent : values()) {
            if (intent.label.equals(normalized)) {
                return intent;
            }
        }
        return NEUTRAL;
    }
}
