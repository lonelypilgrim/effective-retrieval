package io.effective.retrieval.core.api.model.claims;

import java.util.Objects;

/**
 * Feature 321 (FR-023): evidence for one claim verdict. <strong>Exactly two shapes</strong>, mirroring
 * the rule {@code SmellEvidence} already ships for structural findings rather than inventing a third
 * convention.
 *
 * <ul>
 *   <li>{@link #source(String, String, int, int)} — a concrete project-root-relative path with a
 *       1-based line range, drawn from the underlying artifact or link.</li>
 *   <li>{@link #structural(String)} — a marker that SAYS it has no single source line, and why.</li>
 * </ul>
 *
 * <p>A result's evidence list is never empty and never absent. Every negative verdict takes the
 * structural shape by definition — there is no witness for an absence — and so does a confirmed fact
 * whose artifact carries no evidence records. "No evidence" and "evidence not applicable" are the
 * same shape here: a marker. An empty list would be indistinguishable from a bug.
 *
 * @param structural true for a marker (no source line); false for a concrete location
 * @param producer   the producing plugin/extractor (source evidence only; null for structural)
 * @param sourcePath project-root-relative path (source only; null for structural)
 * @param lineStart  1-based start line (source only; null for structural)
 * @param lineEnd    1-based end line (source only; null for structural)
 * @param detail     why there is no single source line (structural only; null for source)
 */
public record ClaimEvidence(
        boolean structural,
        String producer,
        String sourcePath,
        Integer lineStart,
        Integer lineEnd,
        String detail
) {

    public ClaimEvidence {
        if (structural) {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("structural claim evidence requires a detail");
            }
            if (sourcePath != null || lineStart != null || lineEnd != null) {
                throw new IllegalArgumentException(
                        "structural claim evidence must not carry a path or line range");
            }
        } else {
            Objects.requireNonNull(sourcePath, "source claim evidence requires a sourcePath");
            Objects.requireNonNull(lineStart, "source claim evidence requires a lineStart");
            Objects.requireNonNull(lineEnd, "source claim evidence requires a lineEnd");
            if (lineEnd < lineStart) {
                throw new IllegalArgumentException("lineEnd must be >= lineStart");
            }
            if (detail != null) {
                throw new IllegalArgumentException("source claim evidence must not carry a detail");
            }
        }
    }

    /** A concrete source location. */
    public static ClaimEvidence source(String producer, String sourcePath, int lineStart, int lineEnd) {
        if (sourcePath == null || sourcePath.isBlank()) {
            throw new IllegalArgumentException("source claim evidence path is required");
        }
        return new ClaimEvidence(false, producer, sourcePath, lineStart, lineEnd, null);
    }

    /** A marker stating that no single source line exists, and why. */
    public static ClaimEvidence structural(String detail) {
        return new ClaimEvidence(true, null, null, null, null, detail);
    }
}
