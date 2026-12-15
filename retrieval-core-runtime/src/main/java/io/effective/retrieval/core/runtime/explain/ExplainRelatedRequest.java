package io.effective.retrieval.core.runtime.explain;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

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
        String direction,
        Set<String> allowedLinkTypes
) {
    public static final String STYLE_PROOF = "proof";
    public static final String STYLE_SUMMARY = "summary";
    public static final int DEFAULT_MAX_PATHS = 3;
    public static final int DEFAULT_MAX_DEPTH = 20;
    public static final String DEFAULT_DIRECTION = "forward";

    /** Legacy requests keep the default walk policy. */
    public ExplainRelatedRequest(String from, String to, String style, int maxPaths, int maxDepth, String direction) {
        this(from, to, style, maxPaths, maxDepth, direction, Set.of());
    }

    /** Do not discard a malformed entry: filtering everything out would request an unrestricted walk. */
    public static Set<String> normalizeScope(Collection<?> names) {
        Set<String> scope = new HashSet<>();
        for (Object name : names) {
            if (!(name instanceof String type) || type.isBlank()) {
                throw new IllegalArgumentException("allowedLinkTypes requires nonblank strings");
            }
            scope.add(type.strip());
        }
        return Set.copyOf(scope);
    }

    public ExplainRelatedRequest {
        allowedLinkTypes = normalizeScope(allowedLinkTypes);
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
