package io.effective.retrieval.javaparse.spi;

import java.util.Objects;

/**
 * Feature 242 (FR-019, D4/D5, contracts/call-resolution.md): a caller-scoped query identifying ONE AST
 * call site for ASM-backed retargeting. Unlike the 241 {@link CallQuery} (callee/descriptor-keyed), this
 * query is keyed by the enclosing (caller) method plus the unresolved callee name + arity — the structured
 * enclosing-member identity captured at call-resolution time (D5b), never reverse-parsed from the opaque
 * {@code sourceId}.
 *
 * <p>Feature 302 (FR-004): the query MAY additionally carry the {@link Range} of the call node being
 * resolved. When present, resolution first considers only the invokes whose compiler-attributed line
 * falls INSIDE that range (containment, never equality — a chained call's node begins on one line and
 * its invoke is attributed to another). When absent, invalid, or non-deciding, resolution falls back to
 * the existing whole-bucket rule with its existing outcomes (FR-005a) — supplying a range can never
 * resolve LESS than omitting one.
 *
 * @param callerOwnerFqn the FQN of the type declaring the caller method.
 * @param callerName     the caller method's name ({@code <init>} for constructors).
 * @param callerArity    the caller method's parameter count.
 * @param calleeName     the invoked method's name.
 * @param calleeArity    the invoked method's argument count.
 * @param range          the call node's 1-based inclusive source range, or {@code null} when unknown.
 */
public record CallSiteQuery(
        String callerOwnerFqn,
        String callerName,
        int callerArity,
        String calleeName,
        int calleeArity,
        Range range
) {
    /**
     * Feature 302 (FR-004): a 1-based inclusive source range. A single line is the degenerate range where
     * {@code beginLine == endLine}. A malformed range MUST NOT throw (callers build these from parser
     * positions that can be absent or odd); it is simply {@link #valid() invalid} and matches nothing, so
     * the query behaves exactly as if no position had been supplied.
     *
     * @param beginLine the 1-based inclusive first line of the call node.
     * @param endLine   the 1-based inclusive last line of the call node.
     */
    public record Range(int beginLine, int endLine) {
        /** A range is usable only when both lines are 1-based positive and non-inverted. */
        public boolean valid() {
            return beginLine >= 1 && endLine >= beginLine;
        }

        /** True when {@code line} falls inside this range. Always false for an invalid range. */
        public boolean contains(int line) {
            return valid() && beginLine <= line && line <= endLine;
        }
    }

    public CallSiteQuery {
        callerOwnerFqn = Objects.requireNonNull(callerOwnerFqn, "callerOwnerFqn");
        callerName = Objects.requireNonNull(callerName, "callerName");
        calleeName = Objects.requireNonNull(calleeName, "calleeName");
    }

    /**
     * The pre-302 construction form, retained so every existing caller and test double compiles unchanged.
     * Means "no position known" — the query takes the FR-005a fallback and reports
     * {@code lineAnchoring=no-query-position} if the bucket is still ambiguous.
     */
    public CallSiteQuery(String callerOwnerFqn, String callerName, int callerArity, String calleeName,
            int calleeArity) {
        this(callerOwnerFqn, callerName, callerArity, calleeName, calleeArity, null);
    }

    /** True when this query carries a usable position. */
    public boolean hasValidRange() {
        return range != null && range.valid();
    }
}
