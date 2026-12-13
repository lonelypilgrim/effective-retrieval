package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Map;

/**
 * Feature 160 — namespaced {@code javadoc.*} diagnostic codes for the Javadoc HTML plugin.
 *
 * <p>Every code is declared in {@link JavadocRetrievalPlugin}'s descriptor and asserted == emitted
 * by the descriptor-conformance guard (SC-010). The three high-cardinality (★) codes
 * ({@code documents_unresolved}, {@code documents_ambiguous}, {@code reference_unresolved}) are
 * budget-sampled at {@link #SAMPLE_LIMIT} via {@code context.budgetDiagnostics} + {@code emitBudgeted}.
 */
final class JavadocDiagnosticCodes {

    static final String PRODUCER = "javadoc";

    /** Budget sample limit for the high-cardinality (★) codes (the project convention is 10). */
    static final int SAMPLE_LIMIT = 10;

    /** Unreadable/unparseable HTML file: the file was skipped. */
    static final String PARSE_FAILURE = "javadoc.parse_failure";
    /** Recognizable HTML but not a known Javadoc structure (pre-JDK-11/unknown theme): skipped/partial. */
    static final String UNRECOGNIZED_LAYOUT = "javadoc.unrecognized_layout";
    /** HTML in a root that is plainly not a Javadoc page (index/allclasses/frames/plain): skipped. */
    static final String NON_JAVADOC_HTML = "javadoc.non_javadoc_html";
    /** A Javadoc class page with no class-description (artifact emitted, empty body + marker). */
    static final String MISSING_CLASS_SECTION = "javadoc.missing_class_section";
    /** A {@code section.detail} id not parseable into name+params (best-effort capture, HEURISTIC). */
    static final String UNPARSEABLE_METHOD_ANCHOR = "javadoc.unparseable_method_anchor";
    /** ★ No {@code java.*} candidate matches the erased key ("no java.* match"); no link. */
    static final String DOCUMENTS_UNRESOLVED = "javadoc.documents_unresolved";
    /** ★ &gt;1 {@code java.method} candidates collapse to the same erased key; no link. */
    static final String DOCUMENTS_AMBIGUOUS = "javadoc.documents_ambiguous";
    /** ★ A {@code @see}/{@code @link}/anchor target not in the index; no link. */
    static final String REFERENCE_UNRESOLVED = "javadoc.reference_unresolved";
    /** Per-source reference cap exceeded (records the overflow count). */
    static final String REFERENCES_TRUNCATED = "javadoc.references_truncated";
    /** A class/method body exceeded the char cap (records truncation). */
    static final String CONTENT_TRUNCATED = "javadoc.content_truncated";
    /** A file exceeded the per-file byte cap: skipped (bounded read). */
    static final String FILE_TOO_LARGE = "javadoc.file_too_large";
    /** Configured/auto-detected roots matched zero Javadoc files. */
    static final String NO_ROOTS_MATCH = "javadoc.no_roots_match";
    /** A matched file escapes the project root (symlink): skipped. */
    static final String UNSAFE_PATH = "javadoc.unsafe_path";
    /** An unknown {@code pluginSettings.javadoc.*} key was supplied. */
    static final String UNKNOWN_SETTING = "javadoc.unknown_setting";
    /** A class page declares the same method anchor twice (first wins). */
    static final String DUPLICATE_SECTION = "javadoc.duplicate_section";

    private static final Map<String, DiagnosticSeverity> SEVERITIES = Map.ofEntries(
            Map.entry(PARSE_FAILURE, DiagnosticSeverity.WARN),
            Map.entry(UNRECOGNIZED_LAYOUT, DiagnosticSeverity.WARN),
            Map.entry(NON_JAVADOC_HTML, DiagnosticSeverity.INFO),
            Map.entry(MISSING_CLASS_SECTION, DiagnosticSeverity.WARN),
            Map.entry(UNPARSEABLE_METHOD_ANCHOR, DiagnosticSeverity.WARN),
            Map.entry(DOCUMENTS_UNRESOLVED, DiagnosticSeverity.INFO),
            Map.entry(DOCUMENTS_AMBIGUOUS, DiagnosticSeverity.INFO),
            Map.entry(REFERENCE_UNRESOLVED, DiagnosticSeverity.INFO),
            Map.entry(REFERENCES_TRUNCATED, DiagnosticSeverity.INFO),
            Map.entry(CONTENT_TRUNCATED, DiagnosticSeverity.INFO),
            Map.entry(FILE_TOO_LARGE, DiagnosticSeverity.INFO),
            Map.entry(NO_ROOTS_MATCH, DiagnosticSeverity.INFO),
            Map.entry(UNSAFE_PATH, DiagnosticSeverity.WARN),
            Map.entry(UNKNOWN_SETTING, DiagnosticSeverity.WARN),
            Map.entry(DUPLICATE_SECTION, DiagnosticSeverity.WARN));

    private JavadocDiagnosticCodes() {
    }

    static DiagnosticSeverity severity(String code) {
        return SEVERITIES.get(code);
    }

    static List<String> all() {
        return List.of(
                PARSE_FAILURE,
                UNRECOGNIZED_LAYOUT,
                NON_JAVADOC_HTML,
                MISSING_CLASS_SECTION,
                UNPARSEABLE_METHOD_ANCHOR,
                DOCUMENTS_UNRESOLVED,
                DOCUMENTS_AMBIGUOUS,
                REFERENCE_UNRESOLVED,
                REFERENCES_TRUNCATED,
                CONTENT_TRUNCATED,
                FILE_TOO_LARGE,
                NO_ROOTS_MATCH,
                UNSAFE_PATH,
                UNKNOWN_SETTING,
                DUPLICATE_SECTION);
    }
}
