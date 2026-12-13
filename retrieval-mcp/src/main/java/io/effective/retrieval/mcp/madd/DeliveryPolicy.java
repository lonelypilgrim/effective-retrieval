package io.effective.retrieval.mcp.madd;

import java.util.Locale;

/**
 * Feature 179 (FR-001) — the per-call delivery choice. {@code auto} is the default: as of feature 187
 * (179-FU, FR-012) {@link MaddConfig#defaults()} ship {@code autoDefaultEnabled = true}, so an absent
 * {@code deliveryPolicy} resolves to {@link #AUTO} and over-threshold results defer behind a
 * {@code resultHandle}. {@link MaddConfig#autoDefaultEnabled()} still controls the absent-policy
 * resolution (a custom config with the flag OFF falls back to {@link #DIRECT}); an explicit
 * {@code auto}/{@code defer}/{@code direct} is always honoured as given.
 */
public enum DeliveryPolicy {
    AUTO("auto"),
    DEFER("defer"),
    DIRECT("direct");

    private final String wire;

    DeliveryPolicy(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    /** Tolerant parse: null/blank → null (caller applies the gate default); unknown → rejected. */
    public static DeliveryPolicy parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "auto" -> AUTO;
            case "defer" -> DEFER;
            case "direct" -> DIRECT;
            default -> throw new IllegalArgumentException(
                    "deliveryPolicy must be 'auto', 'defer', or 'direct' (was: '" + value.trim() + "')");
        };
    }

    /**
     * Resolves the effective policy: an absent policy resolves to {@code auto} when
     * {@code autoDefaultEnabled} is ON (the shipped default since 187 FR-012), else {@code direct}; an
     * explicit policy is honoured as-is.
     */
    public static DeliveryPolicy resolve(String requested, boolean autoDefaultEnabled) {
        DeliveryPolicy parsed = parse(requested);
        if (parsed != null) {
            return parsed;
        }
        return autoDefaultEnabled ? AUTO : DIRECT;
    }
}
