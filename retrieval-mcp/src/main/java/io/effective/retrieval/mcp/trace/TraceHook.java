package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The capture call the tool-call path makes (feature 370, FR-001, FR-010).
 *
 * <p>Lives here rather than in {@code McpServerMain} deliberately. That class is one of three under
 * the hot-class size freeze (feature 324 / ROADMAP #141), which exists precisely to stop it
 * absorbing more logic -- and shape, digest, predicate and generation handling is logic, not
 * dispatch. What remains at the call site is a clock read, a boolean, and one delegation.
 *
 * <p>Nothing here may fail, slow, or alter a tool call, so every path swallows its own failure.
 */
public final class TraceHook {

    /**
     * Lazily initialised, so a server that never traces never loads the committed resources or the
     * 30 tool schemas behind them. A static field on this class would run its initialiser on the
     * FIRST tools/call of every server, traced or not — FR-008 says the disabled path does no work,
     * and "some work, once" is still work the user did not ask for.
     */
    private static final class Holder {
        private static final TraceCapture CAPTURE = TraceCapture.create();
    }

    private TraceHook() {
    }

    /** Records one completed call. A no-op when {@code tracing} is false. */
    public static void record(CallTraceRecorder recorder, boolean tracing, String toolName,
                              Map<String, Object> arguments, String outcome, String errorCode,
                              long startedAt, long resultBytes, boolean deferred,
                              Supplier<String> generation) {
        if (!tracing) {
            return;
        }
        try {
            ArgumentDigest.Result digest = ArgumentDigest.boundedOf(arguments);
            ArgumentShape shape = Holder.CAPTURE.shape(toolName, arguments);
            recorder.record(toolName, outcome, errorCode,
                    // A digest that hit its ceiling is a bound the entry must report, even when no
                    // shaper cap fired -- otherwise two different argument sets share a digest and
                    // FR-016a(b) counts them as a repeat with nothing in the record to say why.
                    digest.bounded() ? shape.withTruncated() : shape,
                    digest.digest(),
                    Holder.CAPTURE.predicates(toolName, arguments),
                    Math.max(0L, recorder.now() - startedAt),
                    resultBytes,
                    deferred,
                    // Feature 442: the generation this call's binding was SERVED from, with the
                    // connect-time label only while nothing is bound (McpToolGateway.traceGenerationOrNull).
                    // Never a live status read: that takes the writer lock and can persist (370 D15).
                    generationId(generation));
        } catch (Throwable ignored) {
            // Observe-only: a trace failure never reaches the caller.
        }
    }

    /** Serialized size of a canonical result, in bytes; 0 when it cannot be measured. */
    public static long serializedSize(Object canonical) {
        try {
            return ResponseJson.toJson(canonical).getBytes(StandardCharsets.UTF_8).length;
        } catch (Throwable ex) {
            return 0L;
        }
    }

    /**
     * The generation the caller's supplier reports, or null; a supplier that throws reads as null.
     *
     * <p>Production passes {@code gateway::traceGenerationOrNull} (feature 442): the served generation of the
     * active binding, else the connect-time label while unbound. Neither probes, and neither may: the status
     * supplier takes the cross-process index lock and can persist a record (feature 370 research D15).
     */
    public static String generationId(Supplier<String> generation) {
        try {
            return generation == null ? null : generation.get();
        } catch (Throwable ex) {
            return null;
        }
    }

    /** True when a deferred envelope was delivered instead of the result itself. */
    public static boolean isDeferred(Object delivered) {
        return delivered instanceof Map<?, ?> map && map.containsKey("resultHandle");
    }
}
