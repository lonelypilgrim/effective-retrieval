package io.effective.retrieval.core.runtime.review;

/**
 * Feature 212 (RC1a, M1): the single source-location parser shared by the review pipeline. An
 * artifact/hop {@code sourceLocation} appears in several drifted forms across producers:
 * <ul>
 *   <li>{@code path} — bare path, no line coordinates;</li>
 *   <li>{@code path:start:end} — path with a 1-based start (and optional end) line;</li>
 *   <li>{@code path:Lstart} / {@code path:start-end} — line tokens that carry a leading {@code L}
 *       or a {@code start-end} range.</li>
 * </ul>
 *
 * <p>Before this helper, {@link ReviewContextAssembler} and {@link LuceneReviewTargetSearch} each
 * carried their own copy and had drifted: the assembler stripped a leading {@code L} and handled
 * {@code start-end} ranges; the Lucene copy did not. Both now delegate here so the {@code path} and
 * {@code startLine} verdicts are identical regardless of caller.
 */
final class SourceLocations {

    private SourceLocations() {
    }

    /** The path portion of a {@code sourceLocation}: everything before the first {@code ':'}. */
    static String sourcePath(String sourceLocation) {
        if (sourceLocation == null || sourceLocation.isBlank()) {
            return "";
        }
        int colon = sourceLocation.indexOf(':');
        return colon < 0 ? sourceLocation : sourceLocation.substring(0, colon);
    }

    /**
     * The 1-based start line parsed from a {@code sourceLocation}, handling the {@code path:start:end},
     * {@code path:Lstart}, and {@code path:start-end} forms; {@code null} when no line token is present
     * or it is non-numeric.
     */
    static Integer startLine(String sourceLocation) {
        if (sourceLocation == null) {
            return null;
        }
        String[] parts = sourceLocation.split(":");
        if (parts.length < 2) {
            return null;
        }
        String raw = parts[1].trim();
        if (raw.startsWith("L")) {
            raw = raw.substring(1);
        }
        int dash = raw.indexOf('-');
        if (dash >= 0) {
            raw = raw.substring(0, dash);
        }
        try {
            return Integer.valueOf(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
