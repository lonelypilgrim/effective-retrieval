package io.effective.retrieval.mcp.trace;

/**
 * A diagnostic raised AFTER the header exists, appended as its own line (research D14).
 *
 * <p>The header is never rewritten (FR-004), so a mid-session diagnostic cannot go there. Appending
 * a distinct line satisfies FR-022a's "recorded in the record when still writable" without
 * violating append-only. The append is best effort: the commonest mid-session diagnostic is that
 * the destination became unwritable, in which case this append fails too and the record simply
 * ends — the error-stream emission is what always happens.
 *
 * @param kind      literal {@code "diagnostic"}
 * @param code      stable code from {@link TraceDiagnosticCodes}
 * @param atEpochMs from the injected clock
 * @param afterSeq  the last entry written before this diagnostic; 0 when none
 */
public record TraceDiagnosticLine(String kind, String code, long atEpochMs, int afterSeq) {
    public static final String KIND = "diagnostic";

    public static TraceDiagnosticLine of(String code, long atEpochMs, int afterSeq) {
        return new TraceDiagnosticLine(KIND, code, atEpochMs, afterSeq);
    }
}
