package io.effective.retrieval.core.api.model;

/**
 * Closed shared diagnostic-code namespace for core-owned project-profile failures.
 * Plugins may not introduce new {@code profile.*} codes without amending core API.
 */
public final class ProfileDiagnosticCodes {
    public static final String SOURCE_ROOT_MISSING = "profile.source_root_missing";
    public static final String SOURCE_ROOT_FALLBACK = "profile.source_root_fallback";
    public static final String SOURCE_ROOT_INFERRED = "profile.source_root_inferred";
    public static final String SOURCE_ROOT_SKIPPED = "profile.source_root_skipped";
    /**
     * WARN: no conventional source root was found anywhere, so java roots were recovered from the
     * sources' own {@code package} declarations. WARN rather than INFO because a project reaching
     * this branch has a layout no build-tool detector recognised — the operator should know that
     * scope was inferred from the language, not from their build.
     */
    public static final String SOURCE_ROOT_RECOVERED_FROM_PACKAGE =
            "profile.source_root_recovered_from_package";
    /** Feature 098: reused WARN for malformed top-level profile shapes (sourceRoots/include/exclude). */
    public static final String SETTINGS_MALFORMED = "profile.settings_malformed";
    /** Feature 098: WARN for an unrecognized {@code sourceRoots} kind key; the entry is ignored. */
    public static final String UNKNOWN_ROOT_KIND = "profile.unknown_root_kind";
    /** Feature 098: INFO emitted per source-root kind whose auto-detection a profile overrode. */
    public static final String SOURCE_ROOT_OVERRIDDEN = "profile.source_root_overridden";
    /** Feature 098: INFO aggregate count of files skipped by the project-wide file selector. */
    public static final String FILES_EXCLUDED = "profile.files_excluded";
    /** Feature 099: INFO aggregate count of files skipped by a plugin-scoped file selector. */
    public static final String PLUGIN_FILES_EXCLUDED = "profile.plugin_files_excluded";

    private ProfileDiagnosticCodes() {
    }
}
