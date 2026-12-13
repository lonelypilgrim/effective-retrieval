package io.effective.retrieval.core.runtime.source;

/**
 * Bounded, deterministic source-content search request (feature 105). Immutable. The compact constructor
 * CLAMPS every numeric bound to the documented default/ceiling so a caller can never request an unbounded
 * response (constitution VI). v1 matches {@code query} as a literal substring.
 *
 * @since 105
 */
public record SourceSearchRequest(
        String query,
        int maxResults,
        int maxResponseSize,
        int maxContextLines,
        int maxLineLength,
        String pathPrefix,
        String pathGlob,
        String extension
) {
    public static final int DEFAULT_MAX_RESULTS = 50;
    public static final int MAX_RESULTS_CEILING = 500;
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 65536;
    public static final int MAX_RESPONSE_SIZE_CEILING = 262144;
    public static final int DEFAULT_MAX_CONTEXT_LINES = 2;
    public static final int MAX_CONTEXT_LINES_CEILING = 10;
    public static final int DEFAULT_MAX_LINE_LENGTH = 200;
    public static final int MAX_LINE_LENGTH_CEILING = 2048;
    public static final int MIN_LINE_LENGTH = 16;
    /** Per-file byte cap: a file larger than this is scanned only up to the cap (bounded, deterministic). */
    public static final int PER_FILE_BYTE_CAP = 2 * 1024 * 1024;
    /** Leading bytes probed for binary (NUL) detection. */
    public static final int BINARY_PROBE_BYTES = 8192;

    /** Default-bounded request for a literal query. */
    public SourceSearchRequest(String query) {
        this(query, DEFAULT_MAX_RESULTS, DEFAULT_MAX_RESPONSE_SIZE, DEFAULT_MAX_CONTEXT_LINES,
                DEFAULT_MAX_LINE_LENGTH, null, null, null);
    }

    public SourceSearchRequest {
        query = query == null ? "" : query.trim();
        maxResults = clamp(maxResults, 1, MAX_RESULTS_CEILING, DEFAULT_MAX_RESULTS);
        maxResponseSize = clamp(maxResponseSize, 1, MAX_RESPONSE_SIZE_CEILING, DEFAULT_MAX_RESPONSE_SIZE);
        maxContextLines = clampContext(maxContextLines);
        maxLineLength = clamp(maxLineLength, MIN_LINE_LENGTH, MAX_LINE_LENGTH_CEILING, DEFAULT_MAX_LINE_LENGTH);
        pathPrefix = blankToNull(pathPrefix);
        pathGlob = blankToNull(pathGlob);
        extension = normalizeExtension(extension);
    }

    /** True iff the query is blank/empty (the {@code source.empty_query} signal). */
    public boolean isEmptyQuery() {
        return query.isEmpty();
    }

    /** True iff any narrowing (prefix/glob/extension) is configured. */
    public boolean hasNarrowing() {
        return pathPrefix != null || pathGlob != null || extension != null;
    }

    /** Context lines may legitimately be 0 (single-line snippet); only a negative value falls back. */
    private static int clampContext(int value) {
        if (value < 0) {
            return DEFAULT_MAX_CONTEXT_LINES;
        }
        return Math.min(value, MAX_CONTEXT_LINES_CEILING);
    }

    private static int clamp(int value, int min, int max, int fallback) {
        if (value <= 0) {
            return fallback;
        }
        if (value < min) {
            return min;
        }
        return Math.min(value, max);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String normalizeExtension(String value) {
        String ext = blankToNull(value);
        if (ext == null) {
            return null;
        }
        return (ext.startsWith(".") ? ext.substring(1) : ext).toLowerCase();
    }
}
