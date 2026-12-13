package io.effective.retrieval.core.runtime.validate;

import java.util.Collection;

/**
 * Feature 151 — the per-finding + overall severity band (FR-005/FR-009). NO INFO band (gate-1 Q3).
 * Ordering is {@code BREAKING > REVIEW > SAFE}; {@link #overall(Collection)} is the deterministic
 * overall rule: {@code overall = max(finding severities)} and {@code overall=SAFE} iff there are ZERO
 * findings (gate-2 C-C). {@code uncheckedDomains} NEVER affect this value.
 */
public enum Severity {
    /** Nothing the graph tracks breaks. {@code overall=SAFE} iff zero findings. */
    SAFE,
    /** A contract MIGHT break (by-type-wiring ambiguity, INFERRED/HEURISTIC link). Never auto-BREAKING. */
    REVIEW,
    /** A contract the graph reaches with an EXACT/by-name dependency breaks. */
    BREAKING;

    /** The more severe of two bands ({@code BREAKING > REVIEW > SAFE}). */
    public static Severity max(Severity a, Severity b) {
        if (a == null) {
            return b == null ? SAFE : b;
        }
        if (b == null) {
            return a;
        }
        return a.ordinal() >= b.ordinal() ? a : b;
    }

    /**
     * The deterministic overall rating (FR-009): {@code max(severity over the findings)} with
     * {@code overall=SAFE} iff the collection is empty. {@code null} elements are ignored.
     */
    public static Severity overall(Collection<Severity> severities) {
        Severity result = SAFE;
        if (severities == null) {
            return result;
        }
        for (Severity s : severities) {
            result = max(result, s);
        }
        return result;
    }
}
