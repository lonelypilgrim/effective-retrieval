package io.effective.retrieval.core.api.plugin.skip;

import io.effective.retrieval.core.api.model.Diagnostic;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 533 (research D5 as amended by T004, FR-013): which diagnostics are file skips, and in which category.
 *
 * <p>This is part of the extraction contract a plugin writes to (PLUGINS.md). A plugin either names its skip codes
 * by the suffix rule below, or sets {@code details.skipReason}, which always wins:
 *
 * <ol>
 *   <li>A string {@code details.skipReason}: {@code too_large}; {@code parse_failure} or {@code parse_failed};
 *       {@code unreadable}; any other string is {@link SkipCategory#OTHER}.</li>
 *   <li>Otherwise the code's local name (after the first {@code .}), lower-cased with every {@code -} and {@code .}
 *       read as {@code _}, decides by its suffix: {@code file_too_large}; {@code parse_failure},
 *       {@code parse_failed} or {@code parse_error}; {@code read_failure} or {@code read_failed}.</li>
 *   <li>Anything else is not a skip.</li>
 * </ol>
 *
 * <p>The normalisation is why the parse cap's {@code java.parse.file-too-large} and {@code jaxrs.file.too_large}
 * are skips, while {@code java.parse.file-too-large.summary} (which ends in {@code _summary}) is not. The table is
 * checked against an independent copy, {@code specs/533-honest-degradation/measurement/classify533.py}.
 */
public final class SkipReceiptRules {

    /** The detail key a plugin sets to name the category itself. */
    public static final String SKIP_REASON = "skipReason";

    private static final Map<String, SkipCategory> SKIP_REASONS = Map.of(
            "too_large", SkipCategory.TOO_LARGE,
            "parse_failure", SkipCategory.PARSE_FAILED,
            "parse_failed", SkipCategory.PARSE_FAILED,
            "unreadable", SkipCategory.UNREADABLE);

    private record Suffix(String suffix, SkipCategory category) {
    }

    private static final List<Suffix> SUFFIXES = List.of(
            new Suffix("file_too_large", SkipCategory.TOO_LARGE),
            new Suffix("parse_failure", SkipCategory.PARSE_FAILED),
            new Suffix("parse_failed", SkipCategory.PARSE_FAILED),
            new Suffix("parse_error", SkipCategory.PARSE_FAILED),
            new Suffix("read_failure", SkipCategory.UNREADABLE),
            new Suffix("read_failed", SkipCategory.UNREADABLE));

    private SkipReceiptRules() {
    }

    /** The diagnostic's skip category, or empty when it is not a file skip. */
    public static Optional<SkipCategory> classify(Diagnostic diagnostic) {
        if (diagnostic == null) {
            return Optional.empty();
        }
        return classify(diagnostic.code(), diagnostic.details());
    }

    /** As {@link #classify(Diagnostic)}, from the code and details alone. */
    public static Optional<SkipCategory> classify(String code, Map<String, Object> details) {
        if (details != null && details.get(SKIP_REASON) instanceof String reason) {
            return Optional.of(SKIP_REASONS.getOrDefault(reason, SkipCategory.OTHER));
        }
        if (code == null) {
            return Optional.empty();
        }
        int dot = code.indexOf('.');
        String local = (dot < 0 ? code : code.substring(dot + 1)).toLowerCase(Locale.ROOT)
                .replace('-', '_').replace('.', '_');
        for (Suffix suffix : SUFFIXES) {
            if (local.endsWith(suffix.suffix())) {
                return Optional.of(suffix.category());
            }
        }
        return Optional.empty();
    }
}
