package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Writes the trace record (FR-004, FR-010, FR-011b, FR-011c, FR-022a).
 *
 * <p><strong>Opened once at server start, never per call.</strong> A per-call instance would
 * re-mint the session id, pin {@code seq} at 1 and delay the header until the first call, while
 * still passing every isolated unit test.
 *
 * <p><strong>Nothing here may fail, slow, or alter a tool call.</strong> Every write path swallows
 * its failure, emits one coded diagnostic, and goes silent.
 */
public final class CallTraceRecorder {

    private static final CallTraceRecorder DISABLED =
            new CallTraceRecorder(null, null, null, null, null);

    private final Path file;
    private final LongSupplier clock;
    private final PrintStream err;
    private final String sessionId;
    private final String enabledBy;

    private final Object lock = new Object();
    private int seq;
    private boolean writable;
    private boolean diagnosticEmitted;
    private boolean censusRecorded;

    private CallTraceRecorder(Path file, LongSupplier clock, PrintStream err,
                              String sessionId, String enabledBy) {
        this.file = file;
        this.clock = clock;
        this.err = err;
        this.sessionId = sessionId;
        this.enabledBy = enabledBy;
    }

    /** The no-op recorder. {@link #enabled()} is false, so no clock is ever read (FR-008). */
    public static CallTraceRecorder disabled() {
        return DISABLED;
    }

    /**
     * Opens a recorder and writes the header, or returns a disabled one after exactly one
     * diagnostic when the destination cannot be written (FR-011c takes precedence over FR-011b).
     */
    public static CallTraceRecorder open(CallTraceConfig config, LongSupplier clock,
                                         PrintStream err, String generationIdAtStart) {
        if (config == null || !config.enabled()) {
            // Deliberately NOT the shared DISABLED instance: carrying the caller's clock lets a
            // test install one that fails on read, turning "the disabled path is inert" (FR-008)
            // into an assertion instead of a code-review question. writable stays false, so this
            // recorder reports disabled and records nothing.
            return new CallTraceRecorder(null, clock, err, null, null);
        }
        String sessionId = UUID.randomUUID().toString().replace("-", "");
        Path file = config.directory().resolve(sessionId + ".jsonl");
        CallTraceRecorder recorder =
                new CallTraceRecorder(file, clock, err, sessionId, config.enabledBy());
        boolean createdDirectory = false;
        try {
            createdDirectory = !Files.isDirectory(config.directory());
            Files.createDirectories(config.directory());
            TraceHeader header = new TraceHeader(
                    TraceHeader.SCHEMA_VERSION,
                    TraceHeader.CAPTURE_LEVEL,
                    sessionId,
                    clock.getAsLong(),
                    generationIdAtStart,
                    config.enabledBy(),
                    List.of());
            Files.writeString(file, ResponseJson.toJsonRaw(header) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            recorder.writable = true;
            return recorder;
        } catch (Exception ex) {
            // Fail closed: one diagnostic, no file, and no directory WE created left behind --
            // FR-011c says "create no file and no directory", and a stray empty directory would
            // read to an operator as "tracing is on and produced nothing".
            recorder.emitOnce(TraceDiagnosticCodes.DEST_UNWRITABLE, ex);
            recorder.writable = false;
            if (createdDirectory) {
                try {
                    Files.deleteIfExists(config.directory());
                } catch (Exception ignored) {
                    // Best effort; a non-empty directory is somebody else's and must stay.
                }
            }
            return recorder;
        }
    }

    /** False for the disabled recorder AND for one that failed closed at start. */
    public boolean enabled() {
        return file != null && writable;
    }

    public String sessionId() {
        return sessionId;
    }

    public String enabledBy() {
        return enabledBy;
    }

    public long now() {
        return clock == null ? 0L : clock.getAsLong();
    }

    /**
     * Appends one entry as a single atomic line.
     *
     * <p>One buffer, one write, under the recorder lock, on an {@code APPEND} channel — so
     * concurrent calls cannot splice two objects onto one line, which would break FR-004's promise
     * that only the FINAL entry can be damaged.
     */
    public void record(String tool, String outcome, String errorCode, ArgumentShape shape,
                       String digest, Map<String, PredicateSet> predicates, long durationMs,
                       long resultBytes, boolean deferred, String generationId) {
        if (!enabled()) {
            return;
        }
        synchronized (lock) {
            if (!writable) {
                return;
            }
            try {
                TraceEntry entry = new TraceEntry(TraceEntry.KIND, seq + 1, tool, outcome, errorCode,
                        shape, digest, predicates, durationMs, resultBytes, deferred, generationId);
                appendLine(ResponseJson.toJsonRaw(entry));
                seq++;
            } catch (Throwable ex) {
                failOpenOnce(ex);
            }
        }
    }

    /**
     * Appends the per-session index census as one line, best effort, AT MOST ONCE (feature 381,
     * FR-002, FR-016).
     *
     * <p><strong>The once-token is consumed on the CALL, not on a successful write</strong> —
     * {@code censusRecorded = true} is set BEFORE {@link #appendLine}. FR-002's "at most one" and
     * FR-003's "first attempt" are the same token, and this ordering makes the token count attempts
     * rather than successes, which is what those two clauses say.
     *
     * <p><strong>The scenario the first version of this javadoc gave for the ordering cannot
     * occur, and is corrected here rather than left standing.</strong> It claimed that consuming
     * the token only on success would let an attempt whose append failed leave the token unspent, so
     * that a LATER status observation would write a census claiming to be the first. It could not:
     * an append failure runs {@link #failOpenOnce}, which sets {@code writable = false}, and the
     * next call returns at this method's {@code !writable} guard before reaching the token at all.
     * The two orderings are therefore observationally equivalent on today's code — MEASURED, not
     * argued: moving this assignment below the append leaves all 243 trace and census tests in this
     * module green — and this ordering is kept because it does not DEPEND on that coupling. It is
     * correct whether or not a future edit keeps {@code failOpenOnce} latching. What changed here is
     * the reason, not the code.
     *
     * <p>This is the same defect class as the {@code TraceCensusLine} javadoc claim this feature
     * already caught and corrected (see {@code evidence/sabotage/C4-no-sentinel.md}): a published
     * justification that reads as verified and was never run. Two in one feature is the reason it is
     * named here rather than quietly fixed.
     *
     * <p><strong>Nothing here may fail, slow, or alter a tool call.</strong> A census that cannot be
     * written leaves the record valid and simply censusless, which reads as <em>no census taken</em>
     * — an honest fourth outcome rather than a false one. Note the asymmetry this preserves: a
     * failing status ATTEMPT is an outcome and must arrive here as a {@code unavailable} census; only
     * a failing WRITE is swallowed. Collapsing the two makes SC-014 unreachable.
     *
     * <p>{@code afterSeq} is the last entry {@code seq} written before this line. In the production
     * server the first attempt is {@code initialize}, which precedes every {@code tools/call}, so it
     * is 0 there; the field exists so a reader locates the census without assuming a line position.
     */
    public void recordCensus(TraceCensus census) {
        if (!enabled() || census == null) {
            return;
        }
        synchronized (lock) {
            if (censusRecorded || !writable) {
                return;
            }
            censusRecorded = true;
            try {
                appendLine(census.at(now(), seq).toJsonLine());
            } catch (Throwable ex) {
                failOpenOnce(ex);
            }
        }
    }

    private void appendLine(String json) throws IOException {
        Files.write(file, (json + "\n").getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.WRITE, StandardOpenOption.APPEND);
    }

    /**
     * A write failed after the header existed. Emit once, append a diagnostic LINE (never a header
     * rewrite — FR-004), and go silent. The append is best effort: the commonest cause is that the
     * destination became unwritable, in which case it fails too and the record simply ends.
     */
    private void failOpenOnce(Throwable cause) {
        writable = false;
        emitOnce(TraceDiagnosticCodes.WRITE_FAILED, cause);
        try {
            appendLine(ResponseJson.toJsonRaw(
                    TraceDiagnosticLine.of(TraceDiagnosticCodes.WRITE_FAILED, now(), seq)));
        } catch (Throwable ignored) {
            // Best effort by design.
        }
    }

    /** Out-of-band only. Never stdout — that is the protocol stream (FR-022a). */
    private void emitOnce(String code, Throwable cause) {
        if (diagnosticEmitted || err == null) {
            return;
        }
        diagnosticEmitted = true;
        err.println("[trace] " + code + ": " + (cause == null ? "" : String.valueOf(cause.getMessage())));
    }

}
