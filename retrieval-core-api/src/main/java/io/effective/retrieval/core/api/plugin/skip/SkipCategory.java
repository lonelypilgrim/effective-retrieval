package io.effective.retrieval.core.api.plugin.skip;

import java.util.Locale;

/**
 * Feature 533 (FR-013): why a plugin skipped a file. The wire spelling is the lower-case name.
 */
public enum SkipCategory {
    TOO_LARGE,
    PARSE_FAILED,
    UNREADABLE,
    OTHER;

    /** The wire spelling: {@code too_large}, {@code parse_failed}, {@code unreadable}, {@code other}. */
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The category whose {@link #wire()} spelling is exactly {@code wire}; empty for anything else. */
    public static java.util.Optional<SkipCategory> fromWire(String wire) {
        for (SkipCategory category : values()) {
            if (category.wire().equals(wire)) {
                return java.util.Optional.of(category);
            }
        }
        return java.util.Optional.empty();
    }
}
