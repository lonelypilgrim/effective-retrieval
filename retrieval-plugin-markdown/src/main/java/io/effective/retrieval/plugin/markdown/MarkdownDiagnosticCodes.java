package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Map;

/**
 * Feature 161 (contracts/diagnostics.md) — namespaced {@code markdown.*} diagnostic codes. Every code
 * is declared in {@link MarkdownRetrievalPlugin}'s descriptor and asserted == emitted by the
 * descriptor-conformance guard (SC-012). The two high-cardinality (★) codes
 * ({@link #REFERENCE_UNRESOLVED}, {@link #REFERENCE_AMBIGUOUS}) are budget-sampled at
 * {@link #SAMPLE_LIMIT} via {@code context.budgetDiagnostics} + {@code emitBudgeted}.
 */
final class MarkdownDiagnosticCodes {

    static final String PRODUCER = "markdown";

    /** Budget sample limit for the high-cardinality (★) codes (the project convention is 10). */
    static final int SAMPLE_LIMIT = 10;

    static final String DUPLICATE_HEADING_SLUG = "markdown.duplicate_heading_slug";
    static final String FRONTMATTER_MALFORMED = "markdown.frontmatter_malformed";
    static final String UNKNOWN_KIND = "markdown.unknown_kind";
    static final String UNKNOWN_STATUS = "markdown.unknown_status";
    /** ★ A backtick span matches no indexed artifact; no link. */
    static final String REFERENCE_UNRESOLVED = "markdown.reference_unresolved";
    /** ★ A backtick span matches ≥2 candidates; no link. */
    static final String REFERENCE_AMBIGUOUS = "markdown.reference_ambiguous";
    static final String REFERENCES_TRUNCATED = "markdown.references_truncated";
    static final String SUPERSESSION_UNRESOLVED = "markdown.supersession_unresolved";
    static final String EXCLUDED = "markdown.excluded";
    static final String CONTENT_TRUNCATED = "markdown.content_truncated";
    static final String FILE_TOO_LARGE = "markdown.file_too_large";
    static final String NON_MARKDOWN_FILE = "markdown.non_markdown_file";
    static final String UNSAFE_PATH = "markdown.unsafe_path";
    static final String UNKNOWN_SETTING = "markdown.unknown_setting";
    /** A known {@code pluginSettings.markdown.*} numeric key holds a non-numeric value; default used. */
    static final String MALFORMED_SETTINGS = "markdown.malformed_settings";

    private static final Map<String, DiagnosticSeverity> SEVERITIES = Map.ofEntries(
            Map.entry(DUPLICATE_HEADING_SLUG, DiagnosticSeverity.INFO),
            Map.entry(FRONTMATTER_MALFORMED, DiagnosticSeverity.INFO),
            Map.entry(UNKNOWN_KIND, DiagnosticSeverity.INFO),
            Map.entry(UNKNOWN_STATUS, DiagnosticSeverity.INFO),
            Map.entry(REFERENCE_UNRESOLVED, DiagnosticSeverity.INFO),
            Map.entry(REFERENCE_AMBIGUOUS, DiagnosticSeverity.INFO),
            Map.entry(REFERENCES_TRUNCATED, DiagnosticSeverity.INFO),
            Map.entry(SUPERSESSION_UNRESOLVED, DiagnosticSeverity.INFO),
            Map.entry(EXCLUDED, DiagnosticSeverity.INFO),
            Map.entry(CONTENT_TRUNCATED, DiagnosticSeverity.INFO),
            Map.entry(FILE_TOO_LARGE, DiagnosticSeverity.INFO),
            Map.entry(NON_MARKDOWN_FILE, DiagnosticSeverity.INFO),
            Map.entry(UNSAFE_PATH, DiagnosticSeverity.WARN),
            Map.entry(UNKNOWN_SETTING, DiagnosticSeverity.WARN),
            Map.entry(MALFORMED_SETTINGS, DiagnosticSeverity.WARN));

    private MarkdownDiagnosticCodes() {
    }

    static DiagnosticSeverity severity(String code) {
        return SEVERITIES.get(code);
    }

    static List<String> all() {
        return List.of(
                DUPLICATE_HEADING_SLUG,
                FRONTMATTER_MALFORMED,
                UNKNOWN_KIND,
                UNKNOWN_STATUS,
                REFERENCE_UNRESOLVED,
                REFERENCE_AMBIGUOUS,
                REFERENCES_TRUNCATED,
                SUPERSESSION_UNRESOLVED,
                EXCLUDED,
                CONTENT_TRUNCATED,
                FILE_TOO_LARGE,
                NON_MARKDOWN_FILE,
                UNSAFE_PATH,
                UNKNOWN_SETTING,
                MALFORMED_SETTINGS);
    }
}
