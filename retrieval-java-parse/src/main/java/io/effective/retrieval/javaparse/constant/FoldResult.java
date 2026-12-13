package io.effective.retrieval.javaparse.constant;

import java.util.Set;

/**
 * Feature 517: the outcome of folding one annotation value expression.
 *
 * @param value          the folded value ({@code String}, {@code Boolean}, a {@code Number} or a
 *                       {@code Character}); {@code null} unless {@code outcome} is {@link Outcome#FOLDED}
 * @param outcome        {@link Outcome#FOLDED} or the reason of the first refusal, left to right
 * @param operand        for a refusal, the first operand (left to right, as written) that could not be folded;
 *                       for {@link Outcome#LIMIT} the bound reached ({@code references}, {@code depth},
 *                       {@code steps}, {@code text}); {@code null} when folded
 * @param asWritten      the whole expression as written
 * @param consultedPaths every project-relative path a lookup read, hits and misses, including the site's own
 * @param crossFile      {@code consultedPaths} holds a path other than the site's own file, or a name on the
 *                       way was bound to nothing (or to several declarations): an edit to another existing
 *                       project file could change this result (spec FR-011 (a)/(b))
 */
public record FoldResult(Object value, Outcome outcome, String operand, String asWritten, Set<String> consultedPaths,
        boolean crossFile) {

    public FoldResult {
        consultedPaths = Set.copyOf(consultedPaths);
    }

    /** Why a value did, or did not, fold. Every refusal is a stable diagnostic reason. */
    public enum Outcome {
        FOLDED,
        /** A name bound to no declaration in the project source tree, and to no library type either. */
        UNBOUND,
        /** A name bound only through a type outside the project source tree (a library constant). */
        EXTERNAL,
        /** Two or more declarations compete for a name; the evaluator never picks one. */
        AMBIGUOUS,
        /** Bound to a project field that is not a constant variable ({@code static final String/boolean}). */
        NOT_CONSTANT,
        /** An expression form outside JLS 15.29's subset the evaluator supports (a method call, ...). */
        UNSUPPORTED_FORM,
        /** The constant's initializer refers back to itself. */
        CYCLE,
        /** A simple name read before its declaration within the same type. */
        FORWARD_REFERENCE,
        /** A bound was reached; {@code operand} names it. */
        LIMIT;

        /** The diagnostic spelling: lower-case, as plugin diagnostics spell their reasons. */
        public String reason() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public boolean folded() {
        return outcome == Outcome.FOLDED;
    }

    /** The folded text, or {@code null} when the value did not fold or folded to a non-string constant. */
    public String text() {
        return value instanceof String text ? text : null;
    }

    /**
     * This result for a consumer that needs a {@code String}: a value that folded to a non-string constant
     * (a number, a boolean) is refused as {@link Outcome#UNSUPPORTED_FORM}, naming the whole expression.
     */
    public FoldResult requireText() {
        return !folded() || value instanceof String ? this
                : new FoldResult(null, Outcome.UNSUPPORTED_FORM, asWritten, asWritten, consultedPaths, crossFile);
    }
}
