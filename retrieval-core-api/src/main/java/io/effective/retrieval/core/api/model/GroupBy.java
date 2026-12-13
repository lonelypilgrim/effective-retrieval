package io.effective.retrieval.core.api.model;

import java.util.Locale;

/**
 * Feature 407 (ROADMAP #324): the {@code groupBy} projection of a {@code search_artifacts} page.
 * {@code NONE} is the flat page every caller has always received; {@code FILE} serves the same rows,
 * in the same rank order, nested under one header per source file.
 *
 * <p>An output-shaping control like feature 179's {@link DetailLevel}, and parsed the same way: an
 * unknown non-blank value is REJECTED rather than resolved to the default (research R2), because a
 * flat page returned for a typo is a wrong answer the caller cannot detect. The constitution's
 * open-string rule for {@code appendixPlacement}/{@code tieBreak} concerns plugin extension points; a
 * projection vocabulary is not one.
 */
public enum GroupBy {
    NONE,
    FILE;

    /** The lower-case value a caller writes and the schema declares. */
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static GroupBy parse(String value) {
        if (value == null || value.isBlank()) {
            return NONE;
        }
        try {
            return GroupBy.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "groupBy must be 'none' or 'file' (was: '" + value.trim() + "')");
        }
    }
}
