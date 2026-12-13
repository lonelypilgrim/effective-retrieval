package io.effective.retrieval.core.api.model;

import java.util.Objects;

/**
 * Feature 127: a structured, honest coordinate for a search result artifact — derived at index time
 * from the artifact's primary {@link Evidence}, stored in the Lucene document, and surfaced on every
 * search result.
 *
 * <p>Invariants (enforced by the compact constructor):
 * <ul>
 *   <li>{@link RangePrecision#ARTIFACT_RANGE} ⇒ {@code startLine} non-null, {@code endLine > startLine}.</li>
 *   <li>{@link RangePrecision#DECLARATION_LINE} ⇒ both non-null, {@code startLine == endLine}.</li>
 *   <li>{@link RangePrecision#FILE_ONLY} ⇒ both lines null.</li>
 *   <li>{@link RangePrecision#DERIVED_FROM_SOURCE_LOCATION} ⇒ both non-null, {@code endLine >= startLine}
 *       (single-line parse gives start==end).</li>
 *   <li>{@link RangePrecision#UNKNOWN} ⇒ both lines null.</li>
 *   <li>When both lines are non-null: {@code endLine >= startLine} (inherited from {@link Evidence}).</li>
 *   <li>{@code rangePrecision} and {@code coordinateSource} must not be null.</li>
 * </ul>
 *
 * <p>The {@code path} field is project-root-relative when present (C6). It may be null for
 * {@link RangePrecision#UNKNOWN}.
 *
 * @since 127
 */
public record SourceLocation(
        String path,
        Integer startLine,
        Integer endLine,
        RangePrecision rangePrecision,
        CoordinateSource coordinateSource
) {
    public SourceLocation {
        Objects.requireNonNull(rangePrecision, "rangePrecision");
        Objects.requireNonNull(coordinateSource, "coordinateSource");

        // Guard: endLine >= startLine when both are non-null
        if (startLine != null && endLine != null && endLine < startLine) {
            throw new IllegalArgumentException(
                    "endLine (" + endLine + ") must be >= startLine (" + startLine + ")");
        }

        switch (rangePrecision) {
            case ARTIFACT_RANGE -> {
                if (startLine == null || endLine == null) {
                    throw new IllegalArgumentException(
                            "ARTIFACT_RANGE requires non-null startLine and endLine");
                }
                if (!endLine.equals(startLine) && endLine <= startLine) {
                    throw new IllegalArgumentException(
                            "ARTIFACT_RANGE requires endLine > startLine, got start=" + startLine + " end=" + endLine);
                }
                if (endLine.equals(startLine)) {
                    throw new IllegalArgumentException(
                            "ARTIFACT_RANGE requires endLine > startLine (equal lines = DECLARATION_LINE), got "
                                    + startLine);
                }
            }
            case DECLARATION_LINE -> {
                if (startLine == null || endLine == null) {
                    throw new IllegalArgumentException(
                            "DECLARATION_LINE requires non-null startLine and endLine");
                }
                if (!startLine.equals(endLine)) {
                    throw new IllegalArgumentException(
                            "DECLARATION_LINE requires startLine == endLine, got start=" + startLine + " end="
                                    + endLine);
                }
            }
            case FILE_ONLY -> {
                if (startLine != null || endLine != null) {
                    throw new IllegalArgumentException(
                            "FILE_ONLY requires null startLine and endLine, got start=" + startLine + " end="
                                    + endLine);
                }
                // 127 review C1: FILE_ONLY means a file path IS known.
                if (path == null || path.isBlank()) {
                    throw new IllegalArgumentException("FILE_ONLY requires a non-null, non-blank path");
                }
            }
            case DERIVED_FROM_SOURCE_LOCATION -> {
                if (startLine == null || endLine == null) {
                    throw new IllegalArgumentException(
                            "DERIVED_FROM_SOURCE_LOCATION requires non-null startLine and endLine");
                }
            }
            case UNKNOWN -> {
                if (startLine != null || endLine != null) {
                    throw new IllegalArgumentException(
                            "UNKNOWN requires null startLine and endLine, got start=" + startLine + " end=" + endLine);
                }
                // 127 review C1: UNKNOWN means no trustworthy coordinate at all, including no path.
                if (path != null) {
                    throw new IllegalArgumentException("UNKNOWN requires a null path, got " + path);
                }
            }
        }
    }
}
