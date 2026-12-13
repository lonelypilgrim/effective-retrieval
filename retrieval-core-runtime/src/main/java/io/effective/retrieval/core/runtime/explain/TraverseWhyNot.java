package io.effective.retrieval.core.runtime.explain;

/**
 * Feature 254 — the traverse-specific why-not block surfaced on an EMPTY {@code traverse} result so an
 * agent gets an actionable next step instead of a bare void. Three immutable string fields (FR-002):
 * a machine-stable {@code code}, a human/agent {@code message} explaining why the result is empty, and
 * a {@code recovery} describing what to do next (which may embed a {@code ", "}-joined candidate-id
 * list, FR-004). Pure data carrier — classification lives in {@link TraverseWhyNotClassifier}.
 *
 * <p>The Java constant NAMES are SCREAMING_SNAKE_CASE but the emitted {@code code} VALUES are
 * lowercase snake_case (data-model.md §TraverseWhyNot) — never emit the constant name.
 */
public record TraverseWhyNot(String code, String message, String recovery) {

    /** From-id resolves to no snapshot node AND zero prefix candidates (genuinely unknown endpoint). */
    public static final String MISSING_ENDPOINT = "missing_endpoint";

    /** Bare method id (no {@code (}) with ≥2 prefix candidates — ambiguous, signature missing. */
    public static final String OVERLOADED_METHOD_ID = "overloaded_method_id";

    /** A {@code java.class} node, reverse/both direction, zero incoming edges of the active filter. */
    public static final String CLASS_NODE_NO_INCOMING = "class_node_no_incoming";

    /** Generic fallback — endpoint exists/resolves but no path within the searched bounds. */
    public static final String NO_PATH_WITHIN_BOUNDS = "no_path_within_bounds";

    /**
     * Feature 345 (final review round 3) — the generation carries a verdict (structural implausibility or
     * a coverage violation) that makes an ABSENCE claim untrustworthy, so this empty result is a claim
     * about the INDEX, not about the graph.
     *
     * <p>Spelled identically to {@code explain_related}'s {@code WhyNot.ABSENCE_NOT_TRUSTWORTHY} on
     * purpose: an agent filtering on codes must be able to tell a claim about the graph from a claim
     * about the index with ONE code, on every surface that can make it. It is a distinct code rather than
     * reworded {@link #NO_PATH_WITHIN_BOUNDS} prose for the same reason 337 made it distinct there.
     */
    public static final String ABSENCE_NOT_TRUSTWORTHY = "absence_not_trustworthy";
}
