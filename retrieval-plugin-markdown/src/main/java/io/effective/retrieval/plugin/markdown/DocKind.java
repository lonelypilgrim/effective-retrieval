package io.effective.retrieval.plugin.markdown;

import java.util.Locale;

/**
 * Feature 161 (FR-013) — the v1 documentation-kind taxonomy. String values are the cross-plugin
 * forward vocabulary: {@code javadoc} is the value feature 160 writes (accepted here, never produced
 * by this plugin). Unknown frontmatter {@code type:} values are kept as their literal string on the
 * artifact and map to {@link #UNKNOWN} for trust derivation (see {@link #fromString}).
 */
enum DocKind {
    JAVADOC("javadoc"),
    GUIDE("guide"),
    ADR("adr"),
    README("readme"),
    SPEC("spec"),
    CHANGELOG("changelog"),
    PROPOSAL("proposal"),
    RESEARCH("research"),
    WIKI("wiki"),
    UNKNOWN("unknown");

    private final String value;

    DocKind(String value) {
        this.value = value;
    }

    String value() {
        return value;
    }

    /** Tolerant parse: an unrecognized (or null/blank) value maps to {@link #UNKNOWN}. */
    static DocKind fromString(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (DocKind kind : values()) {
            if (kind.value.equals(normalized)) {
                return kind;
            }
        }
        return UNKNOWN;
    }

    /** True when the raw string is one of the recognized kind values. */
    static boolean isKnown(String raw) {
        if (raw == null) {
            return false;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (DocKind kind : values()) {
            if (kind.value.equals(normalized)) {
                return true;
            }
        }
        return false;
    }
}
