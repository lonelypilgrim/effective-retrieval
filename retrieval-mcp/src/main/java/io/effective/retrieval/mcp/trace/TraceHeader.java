package io.effective.retrieval.mcp.trace;

import java.util.List;
import java.util.Map;

/**
 * Line 1 of every trace record (FR-005, FR-011b).
 *
 * <p>{@code generationIdAtStart} is serialized as an explicit JSON {@code null} when no generation
 * is bound, never as an omitted key — an omitted key and a recorded absence are different facts.
 *
 * @param schemaVersion       literal {@code 2} (feature 381 raised it from 1 when the
 *                            {@code census} line kind joined {@code entry} and
 *                            {@code diagnostic}; the contract enumerates the kinds
 *                            CLOSED, so leaving it at 1 would make version 1 mean two
 *                            different things). Readers accept the declared SET
 *                            {@code TraceSummariser.SUPPORTED_SCHEMA_VERSIONS}, so a
 *                            version-1 record still reads in full.
 * @param captureLevel        literal {@code "shape-only"} — the sole level in this version (FR-014)
 * @param sessionId           opaque 32-char hex, derived from nothing (research D13)
 * @param startedAtEpochMs    from the injected clock (TQ-006)
 * @param generationIdAtStart the trace generation ({@code McpToolGateway.traceGenerationOrNull}) when
 *                            the recorder opened, or {@code null}: the generation the binding has
 *                            SERVED if one is bound (feature 442), else the cached connect status.
 *                            In the current server this is null in practice: the recorder opens
 *                            as the first statement of {@code serve}, before any call is served
 *                            and before {@code initialize} writes the status cache.
 *                            Kept rather than removed because it costs nothing and becomes
 *                            meaningful the moment anything observes a status earlier -- but no
 *                            reader should expect a value here today. ROADMAP #251.
 * @param enabledBy           {@code "env"} -- the only source since FR-011a was narrowed
 *                            to environment-only during the diff gate (see ROADMAP #250). The field
 *                            stays because a record must say what turned it on, and a later source
 *                            must not make existing records ambiguous.
 * @param diagnostics         codes raised BEFORE line 1 was written; the header is never rewritten
 */
public record TraceHeader(
        int schemaVersion,
        String captureLevel,
        String sessionId,
        long startedAtEpochMs,
        String generationIdAtStart,
        String enabledBy,
        List<Map<String, Object>> diagnostics
) {
    public static final int SCHEMA_VERSION = 2;
    public static final String CAPTURE_LEVEL = "shape-only";

    public TraceHeader {
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }
}
