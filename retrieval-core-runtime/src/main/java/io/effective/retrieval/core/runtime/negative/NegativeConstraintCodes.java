package io.effective.retrieval.core.runtime.negative;

import java.util.Set;

/**
 * Feature 166 — the CLOSED set of namespaced constraint-rule codes and config-diagnostic codes for the
 * {@code negativeConstraints} block. Rule codes name a hazard ({@code negative.do_not_*}); config codes name a
 * profile-loader diagnostic ({@code negative.config.*}) surfaced via {@code configWarnings}, never a hard
 * failure (FR-015).
 *
 * <p>Every constant here is a registered namespaced STRING; no plugin package is imported (Principle I).
 */
public final class NegativeConstraintCodes {

    private NegativeConstraintCodes() {
    }

    // ===== Rule codes (FR-005..FR-009) =====
    public static final String DO_NOT_RENAME = "negative.do_not_rename";
    public static final String DO_NOT_MOVE_CLASS = "negative.do_not_move_class";
    public static final String DO_NOT_CHANGE_SIGNATURE = "negative.do_not_change_signature";
    public static final String DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION =
            "negative.do_not_edit_table_without_migration";
    public static final String DO_NOT_EDIT_GENERATED = "negative.do_not_edit_generated";

    /** The CLOSED set of rule codes a profile may reference (for unknown-code validation). */
    public static final Set<String> RULE_CODES = Set.of(
            DO_NOT_RENAME, DO_NOT_MOVE_CLASS, DO_NOT_CHANGE_SIGNATURE,
            DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION, DO_NOT_EDIT_GENERATED);

    // ===== Config-diagnostic codes (configWarnings; FR-015 / O2-glob) =====
    public static final String CONFIG_UNKNOWN_RULE = "negative.config.unknown_rule";
    public static final String CONFIG_MALFORMED_SETTINGS = "negative.config.malformed_settings";
    public static final String CONFIG_MALFORMED_GLOB = "negative.config.malformed_glob";
    public static final String CONFIG_TOO_MANY_GLOBS = "negative.config.too_many_globs";
}
