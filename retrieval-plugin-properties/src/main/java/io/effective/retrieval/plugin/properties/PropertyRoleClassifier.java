package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Feature 290 (T009/data-model §1) — pure, framework-agnostic classifier stamping a deterministic
 * {@code role} curated field on every {@code config.property}: {@code sql-statement} |
 * {@code message-bundle} | {@code runtime-config}. First-match-wins (FR-003): SQL detection (via the
 * core-api {@link SqlTableReferenceExtractor#looksLikeSql(String)}, feature 288 reuse) takes priority
 * over the generic i18n KEY-shape/locale-suffix/filename-base signal, which in turn takes priority over
 * the {@code runtime-config} default. Depends only on core-api — no framework/DSL/config-format/corpus
 * literal (Principle I / SC-005). MUST be called on the SCRUBBED (redaction-safe) value, never the raw
 * value — the extractor wiring (T010) enforces this call order.
 */
public final class PropertyRoleClassifier {

    static final String ROLE_SQL_STATEMENT = "sql-statement";
    static final String ROLE_MESSAGE_BUNDLE = "message-bundle";
    static final String ROLE_RUNTIME_CONFIG = "runtime-config";

    // CONSTANT_CASE key shape: >=2 all-caps/digit segments joined by underscores, no dots — the primary
    // i18n KEY signal. A lowercase-dotted runtime key (db.url) never matches.
    private static final Pattern CONSTANT_CASE_KEY = Pattern.compile("^[A-Z0-9]+(?:_[A-Z0-9]+)+$");
    // Locale-suffixed file name: messages_en.properties / labels_en_US.properties.
    private static final Pattern LOCALE_SUFFIXED_FILE = Pattern.compile(
            ".*_[a-z]{2}(_[A-Z]{2})?\\.properties$");
    // Trailing locale suffix stripped from a filename BASE before the minimal i18n token-set match
    // (case-insensitive here — the base-token comparison itself is case-insensitive).
    private static final Pattern TRAILING_LOCALE_SUFFIX = Pattern.compile(
            "_[a-zA-Z]{2}(_[a-zA-Z]{2})?$");
    // Minimal i18n filename-BASE token set (FR-013): filename base ONLY, never a directory segment.
    private static final java.util.Set<String> I18N_FILENAME_BASES =
            java.util.Set.of("messages", "labels", "i18n", "bundle", "resources");

    private PropertyRoleClassifier() {
    }

    /**
     * Classifies {@code (key, relativePath, scrubbedValue)} into one of the three fixed role labels.
     * Null-safe on every parameter; never throws.
     */
    public static String classify(String key, String relativePath, String scrubbedValue) {
        if (SqlTableReferenceExtractor.looksLikeSql(scrubbedValue)) {
            return ROLE_SQL_STATEMENT;
        }
        if (isI18nSignal(key, relativePath)) {
            return ROLE_MESSAGE_BUNDLE;
        }
        return ROLE_RUNTIME_CONFIG;
    }

    private static boolean isI18nSignal(String key, String relativePath) {
        if (key != null && CONSTANT_CASE_KEY.matcher(key).matches()) {
            return true;
        }
        String fileName = fileName(relativePath);
        if (fileName == null) {
            return false;
        }
        if (LOCALE_SUFFIXED_FILE.matcher(fileName).matches()) {
            return true;
        }
        return I18N_FILENAME_BASES.contains(filenameBase(fileName));
    }

    /** Reduces {@code relativePath} to its LAST path segment (file name) — directory segments never
     * participate in the file-shape checks (FR-013). */
    private static String fileName(String relativePath) {
        if (relativePath == null || relativePath.isEmpty()) {
            return null;
        }
        int lastSlash = Math.max(relativePath.lastIndexOf('/'), relativePath.lastIndexOf('\\'));
        return lastSlash < 0 ? relativePath : relativePath.substring(lastSlash + 1);
    }

    /** The file name with the {@code .properties} extension and any trailing locale suffix stripped,
     * lower-cased — compared against the minimal i18n token set. */
    private static String filenameBase(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        String withoutExtension = lower.endsWith(".properties")
                ? lower.substring(0, lower.length() - ".properties".length())
                : lower;
        return TRAILING_LOCALE_SUFFIX.matcher(withoutExtension).replaceFirst("");
    }
}
