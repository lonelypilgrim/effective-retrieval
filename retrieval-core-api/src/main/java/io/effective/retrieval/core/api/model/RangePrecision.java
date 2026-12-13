package io.effective.retrieval.core.api.model;

/**
 * Feature 127: describes how precise the coordinate in a {@link SourceLocation} is and what evidence
 * it was derived from. Honest precision — the actual derivation step, never over-claimed.
 *
 * <p>Tiers (D2 ordering):
 * <ol>
 *   <li>{@link #ARTIFACT_RANGE} — primary evidence carries a full line range ({@code end > start}).</li>
 *   <li>{@link #DECLARATION_LINE} — primary evidence carries a single declaration line ({@code start == end}
 *       or {@code lineEnd == null}).</li>
 *   <li>{@link #FILE_ONLY} — a path is known but no usable line; may originate from primary evidence
 *       OR from the legacy {@code sourceLocation} bare-path string (distinguished by
 *       {@link CoordinateSource}).</li>
 *   <li>{@link #DERIVED_FROM_SOURCE_LOCATION} — lines were parsed from the legacy
 *       {@code sourceLocation} string suffix ({@code path:L<s>-L<e>} or {@code path:L<n>});
 *       always has non-null {@code startLine}/{@code endLine}.</li>
 *   <li>{@link #UNKNOWN} — no trustworthy coordinate at all; no path, no lines.</li>
 * </ol>
 *
 * @since 127
 */
public enum RangePrecision {
    /** Primary evidence has a full line range ({@code endLine > startLine}). */
    ARTIFACT_RANGE,

    /** Primary evidence has a single declaration line ({@code startLine == endLine}). */
    DECLARATION_LINE,

    /**
     * A path is known but no usable line information. {@link CoordinateSource} records whether the
     * path came from primary evidence ({@code PRIMARY_EVIDENCE}) or the bare legacy
     * {@code sourceLocation} string ({@code SOURCE_LOCATION_STRING}).
     */
    FILE_ONLY,

    /**
     * Lines were parsed from the legacy {@code sourceLocation} string suffix; always has non-null lines.
     * Never relabelled to {@code ARTIFACT_RANGE} or {@code DECLARATION_LINE} — provenance is recorded.
     */
    DERIVED_FROM_SOURCE_LOCATION,

    /** No trustworthy coordinate; no path, no lines. */
    UNKNOWN
}
