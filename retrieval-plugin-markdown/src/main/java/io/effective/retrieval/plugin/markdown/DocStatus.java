package io.effective.retrieval.plugin.markdown;

import java.util.Locale;

/**
 * Feature 161 (FR-014) — the v1 documentation-status taxonomy. {@code active} is the value feature
 * 160 writes. Unknown frontmatter {@code status:} values are kept as their literal string on the
 * artifact and are treated as {@link #ACTIVE} for trust derivation (see {@link DocTrust#derive}).
 */
enum DocStatus {
    ACTIVE("active"),
    DRAFT("draft"),
    ACCEPTED("accepted"),
    REJECTED("rejected"),
    PROPOSED("proposed"),
    SUPERSEDED("superseded"),
    DEPRECATED("deprecated"),
    ARCHIVED("archived");

    private final String value;

    DocStatus(String value) {
        this.value = value;
    }

    String value() {
        return value;
    }

    /**
     * Tolerant parse: an unrecognized (or null/blank) value maps to {@link #ACTIVE} (the conservative
     * "treat unknown status as active for derivation" rule of FR-015). Callers that must preserve the
     * literal unknown string for the served field do so separately ({@link DocClassifier}).
     */
    static DocStatus fromString(String raw) {
        if (raw == null) {
            return ACTIVE;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (DocStatus status : values()) {
            if (status.value.equals(normalized)) {
                return status;
            }
        }
        return ACTIVE;
    }

    /** True when the raw string is one of the recognized status values. */
    static boolean isKnown(String raw) {
        if (raw == null) {
            return false;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (DocStatus status : values()) {
            if (status.value.equals(normalized)) {
                return true;
            }
        }
        return false;
    }
}
