package io.effective.retrieval.core.runtime.context;

/**
 * Feature 180 — a packet diagnostic (e.g. unknown-seed dropped, no-path, stale-generation). {@code severity}
 * is {@code INFO|WARN|ERROR}.
 *
 * <p>Feature 396 (ROADMAP #301) adds {@code omittedSurfaces}: the number of eligible resources whose
 * {@code changeSurface} the rank-1 rule did not embed. It is a TYPED component rather than a number
 * inside {@code message} because a count that exists only in prose cannot be asserted without string
 * matching, and feature 395's final review found a value assertion that was green whether its key was
 * present or gone.
 *
 * <p><b>{@code @JsonInclude(NON_NULL)} is load-bearing.</b> {@code ResponseJson} Rule 1
 * ({@code stripEmpties}) descends into {@code Map} and {@code List} only — it never reaches a record's
 * components — so without the annotation every existing note on every packet would gain
 * {@code "omittedSurfaces":null}, a served-byte change on the identity population FR-006 protects. The
 * same annotation already does the same job for {@code RelatedContextResponse.completeness}.
 *
 * <p>Since feature 498 the record carries class-level {@code NON_EMPTY}, which already omits a null; the
 * component-level {@code NON_NULL} on {@code omittedSurfaces} now only restates it for that one key.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record DiagnosticNote(
        String code,
        String severity,
        String message,
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Integer omittedSurfaces
) {
    /**
     * The pre-396 three-argument form, kept so every existing construction site compiles unchanged.
     * Feature 330 froze constructor arity on this codebase after 291 of 293 call sites made a widening
     * a breaking change; there are only two sites here, and this costs one line.
     */
    public DiagnosticNote(String code, String severity, String message) {
        this(code, severity, message, null);
    }

    public static DiagnosticNote info(String code, String message) {
        return new DiagnosticNote(code, "INFO", message, null);
    }

    public static DiagnosticNote warn(String code, String message) {
        return new DiagnosticNote(code, "WARN", message, null);
    }

    /** The only producer of a counted note (feature 396 FR-001a). */
    public static DiagnosticNote info(String code, String message, int omittedSurfaces) {
        return new DiagnosticNote(code, "INFO", message, omittedSurfaces);
    }
}
