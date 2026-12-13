package io.effective.retrieval.plugin.liquibase;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 106: profile-driven configuration for changelog discovery. By default the plugin discovers
 * entry-point changelogs generically (scan accepted {@code .xml} files and parse those whose root element is
 * {@code databaseChangeLog}); a profile may name explicit entry points under
 * {@code pluginSettings.liquibase.changelogs} (project-root-relative paths) to narrow discovery on large
 * repositories. Kept intentionally small for v1.
 *
 * <p>Feature 108: an additive {@code pluginSettings.liquibase.searchPath} setting — a list of
 * project-root-relative resource-root paths — lets wrapper changelogs whose {@code <include>} paths are
 * relative to a resource root (e.g. {@code api/src/main/resources}) resolve. This record is a <em>pure
 * parser</em>: it parses the list shape and FLAGS shape-level malformation (a non-list value) via
 * {@link #searchPathMalformed()}, but it performs no filesystem access and emits no diagnostics — the
 * filesystem checks (escaping/non-existent roots) and the single budgeted {@code liquibase.malformed_settings}
 * WARN are the extractor's responsibility (it owns the project root + diagnostics list).
 *
 * <p>Feature 100: {@code pluginSettings.liquibase.filePatterns} — a list of file-name glob patterns for
 * the ENTRY-POINT discovery walk only (I-6: the changeSetAccept predicate for included changelogs is
 * unchanged). Parsed here as raw strings; validation and fallback are in the extractor.
 */
record LiquibaseConfig(List<String> changelogs, List<String> searchPath, boolean searchPathMalformed,
        List<String> filePatterns) {
    static final String SETTINGS_KEY = "liquibase";
    static final LiquibaseConfig DEFAULT = new LiquibaseConfig(List.of(), List.of(), false, List.of());

    LiquibaseConfig {
        changelogs = List.copyOf(changelogs == null ? List.of() : changelogs);
        searchPath = List.copyOf(searchPath == null ? List.of() : searchPath);
        filePatterns = List.copyOf(filePatterns == null ? List.of() : filePatterns);
    }

    /** Convenience for callers that only pin explicit changelogs (no searchPath, no filePatterns). */
    LiquibaseConfig(List<String> changelogs) {
        this(changelogs, List.of(), false, List.of());
    }

    /** Convenience for callers that pin changelogs and searchPath (no filePatterns). */
    LiquibaseConfig(List<String> changelogs, List<String> searchPath, boolean searchPathMalformed) {
        this(changelogs, searchPath, searchPathMalformed, List.of());
    }

    boolean hasExplicitChangelogs() {
        return !changelogs.isEmpty();
    }

    @SuppressWarnings("unchecked")
    static LiquibaseConfig fromSettings(Map<String, Object> pluginSettings) {
        if (pluginSettings == null || !(pluginSettings.get(SETTINGS_KEY) instanceof Map<?, ?> nested)) {
            return DEFAULT;
        }
        List<String> changelogs = parseStringList(nested.get("changelogs"));
        Object rawSearchPath = nested.get("searchPath");
        boolean searchPathMalformed = rawSearchPath != null && !(rawSearchPath instanceof List<?>);
        List<String> searchPath = parseStringList(rawSearchPath);
        List<String> filePatterns = parseStringList(nested.get("filePatterns"));
        return new LiquibaseConfig(changelogs, searchPath, searchPathMalformed, filePatterns);
    }

    /** Parse a settings value as a normalized list of non-blank strings; a non-list value yields empty. */
    private static List<String> parseStringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> entries = new ArrayList<>();
        for (Object item : list) {
            if (item != null && !item.toString().isBlank()) {
                entries.add(item.toString().replace('\\', '/'));
            }
        }
        return entries;
    }
}
