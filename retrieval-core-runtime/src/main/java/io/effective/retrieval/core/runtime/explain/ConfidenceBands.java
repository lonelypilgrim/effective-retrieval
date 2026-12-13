package io.effective.retrieval.core.runtime.explain;

import java.util.List;

/**
 * Feature 182 (R2) — the weakest-band helper. REUSES the EXISTING {@code Link.precedence} ordering
 * (Link.java:49: MANUAL=4 > EXACT=3 > INFERRED=2 > HEURISTIC=1); the headline band is the band of the
 * hop with the MINIMUM precedence (the least-trusted hop). It does NOT invent a separate trust rank and
 * does NOT use {@code Confidence.weight()}/{@code confidenceWeight} (the multiplicative weight, where
 * MANUAL=0.9 > HEURISTIC=0.6 — a DIFFERENT order that must never drive the band).
 *
 * <p>{@code Link.precedence} is {@code private static}, so the same numeric ordering is duplicated here
 * verbatim (the smallest reuse). T004 pins every pairwise outcome against it.
 */
public final class ConfidenceBands {

    private ConfidenceBands() {
    }

    /** The {@code Link.precedence} numeric rank for a band name; MANUAL=4 ... HEURISTIC=1. */
    static int precedence(String band) {
        return switch (band) {
            case "MANUAL" -> 4;
            case "EXACT" -> 3;
            case "INFERRED" -> 2;
            case "HEURISTIC" -> 1;
            default -> throw new IllegalArgumentException("unknown confidence band: " + band);
        };
    }

    /**
     * The band of the hop with the MINIMUM precedence (the least-trusted hop). Returns {@code null} for
     * an empty list (a zero-length / self-reference path has no aggregate band).
     */
    public static String weakest(List<String> bands) {
        if (bands == null || bands.isEmpty()) {
            return null;
        }
        String weakest = null;
        int weakestPrecedence = Integer.MAX_VALUE;
        for (String band : bands) {
            int p = precedence(band);
            if (p < weakestPrecedence) {
                weakestPrecedence = p;
                weakest = band;
            }
        }
        return weakest;
    }
}
