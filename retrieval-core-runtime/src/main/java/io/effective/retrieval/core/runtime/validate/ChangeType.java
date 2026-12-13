package io.effective.retrieval.core.runtime.validate;

import java.util.Optional;

/**
 * Feature 151 — the planned change to the subject (FR-002, gate-1 Q2). {@code signature-change} is
 * method-only; {@code move} is Java-type/{@code jpa.entity}-only (gate-2 Q6; the five
 * {@link SeverityMatrix#TYPE_KINDS} since feature 500) — those kind
 * restrictions are enforced by the read model, not this enum. An unparseable wire value drives a
 * {@code validation.unsupported_change_type} envelope (FR-015).
 */
public enum ChangeType {
    RENAME("rename"),
    DELETE("delete"),
    SIGNATURE_CHANGE("signature-change"),
    MOVE("move");

    private final String wire;

    ChangeType(String wire) {
        this.wire = wire;
    }

    /** The lowercase hyphenated wire token (e.g. {@code "signature-change"}). */
    public String wire() {
        return wire;
    }

    /**
     * Parse a wire token into a {@link ChangeType}. Trims + lowercases; an unknown/blank/null value →
     * {@link Optional#empty()} (the caller emits {@code validation.unsupported_change_type}).
     */
    public static Optional<ChangeType> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        for (ChangeType type : values()) {
            if (type.wire.equals(normalized)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
