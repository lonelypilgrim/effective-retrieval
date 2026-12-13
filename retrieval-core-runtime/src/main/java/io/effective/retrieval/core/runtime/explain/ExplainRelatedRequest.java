package io.effective.retrieval.core.runtime.explain;

/**
 * Feature 182 — the parsed {@code explain_related} request. {@code to} may be {@code null}/blank
 * (forward-flow special case). {@code style} defaults to {@code proof} (A5); {@code maxPaths}/
 * {@code maxDepth} default to the {@code traverse} target-mode defaults; {@code direction} defaults to
 * {@code forward} (A6). Validation of blank {@code from} and unknown enum values is performed by the
 * formatter/tool, not the record.
 */
public record ExplainRelatedRequest(
        String from,
        String to,
        String style,
        int maxPaths,
        int maxDepth,
        String direction
) {
    public static final String STYLE_PROOF = "proof";
    public static final String STYLE_SUMMARY = "summary";
    public static final int DEFAULT_MAX_PATHS = 3;
    public static final int DEFAULT_MAX_DEPTH = 20;
    public static final String DEFAULT_DIRECTION = "forward";

    public ExplainRelatedRequest {
        style = (style == null || style.isBlank()) ? STYLE_PROOF : style;
        direction = (direction == null || direction.isBlank()) ? DEFAULT_DIRECTION : direction;
        if (maxPaths <= 0) {
            maxPaths = DEFAULT_MAX_PATHS;
        }
        if (maxDepth <= 0) {
            maxDepth = DEFAULT_MAX_DEPTH;
        }
    }

    /** A request with all-default style/bounds/direction. */
    public static ExplainRelatedRequest of(String from, String to) {
        return new ExplainRelatedRequest(from, to, STYLE_PROOF, DEFAULT_MAX_PATHS, DEFAULT_MAX_DEPTH,
                DEFAULT_DIRECTION);
    }
}
