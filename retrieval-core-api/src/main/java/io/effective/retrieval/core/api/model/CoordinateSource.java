package io.effective.retrieval.core.api.model;

/**
 * Feature 127: records which source was used to derive the coordinate in a {@link SourceLocation}.
 *
 * <p>This is the provenance signal: two {@link RangePrecision#FILE_ONLY} results may differ in whether
 * the path came from a structured {@link Evidence} record ({@link #PRIMARY_EVIDENCE}) or from parsing
 * the legacy flat {@code sourceLocation} string ({@link #SOURCE_LOCATION_STRING}).
 *
 * @since 127
 */
public enum CoordinateSource {
    /**
     * The coordinate was derived from the artifact's primary {@link Evidence} ({@code sourcePath},
     * {@code lineStart}, {@code lineEnd}). Covers tiers 1, 2, and 3 in D2.
     */
    PRIMARY_EVIDENCE,

    /**
     * The coordinate was parsed from the legacy flat {@code sourceLocation} string (a bare path or
     * a {@code path:L<s>-L<e>} / {@code path:L<n>} suffix). Covers tiers 4 and 5 in D2.
     */
    SOURCE_LOCATION_STRING,

    /**
     * No coordinate source was usable; corresponds to {@link RangePrecision#UNKNOWN}.
     */
    NONE
}
