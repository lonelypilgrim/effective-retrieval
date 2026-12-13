package io.effective.retrieval.core.runtime.stacktrace;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

/**
 * Feature 193 — the canonical {@code explain_stack_trace} result (ONE model; both surfaces
 * serialize the SAME wire projection — the 168/180 measured==emitted lesson). All lists are in
 * final deterministic order at construction (FR-030).
 *
 * <p>Vocabulary separation (ANALYSIS R3 / research D7): the FRAME-level reason
 * {@code not_indexed} lives only in {@code FrameResolution.unmappedReason}; the TOOL-level unbound
 * diagnosis is {@link #STATUS_NOT_INDEXED} + a coded diagnostic. No shared field carries both.
 *
 * @param status            {@link #STATUS_OK} | {@link #STATUS_NOT_INDEXED} |
 *                          {@link #STATUS_INVALID_INPUT} (never the bare string "deferred" — that
 *                          discriminates the MADD envelope)
 * @param generationId      artifact generation of the pinned snapshot (null on error envelopes)
 * @param graphGenerationId graph generation of the pinned snapshot
 * @param freshness         the service's freshness verdict
 * @param trace             the parse output (empty on error envelopes)
 * @param resolutions       index-aligned with {@code trace.frames()}
 * @param recommendation    never null (error envelopes carry an honest no-frame verdict)
 * @param unmappedSummary   per-reason counts == per-frame statuses exactly (FR-024)
 * @param diagnostics       stable coded diagnostics (invalid-input / not-indexed / binding)
 */
public record StackTraceExplainResult(
        String status,
        String generationId,
        String graphGenerationId,
        String freshness,
        ParsedTrace trace,
        List<FrameResolution> resolutions,
        Recommendation recommendation,
        UnmappedSummary unmappedSummary,
        List<Diagnostic> diagnostics
) {
    public static final String STATUS_OK = "ok";
    public static final String STATUS_NOT_INDEXED = "explain_stack_trace.not_indexed";
    public static final String STATUS_INVALID_INPUT = "explain_stack_trace.invalid_input";

    /** Counts per unmapped reason + total unmapped (FR-024 exact-equality invariant; tested). */
    public record UnmappedSummary(int jdk, int thirdParty, int synthetic, int notIndexed, int total) {
        public static UnmappedSummary tally(List<FrameResolution> resolutions) {
            int jdk = 0;
            int thirdParty = 0;
            int synthetic = 0;
            int notIndexed = 0;
            for (FrameResolution resolution : resolutions) {
                if (!FrameResolution.STATUS_UNMAPPED.equals(resolution.status())) {
                    continue;
                }
                switch (resolution.unmappedReason()) {
                    case FrameResolution.REASON_JDK -> jdk++;
                    case FrameResolution.REASON_THIRD_PARTY -> thirdParty++;
                    case FrameResolution.REASON_SYNTHETIC -> synthetic++;
                    case FrameResolution.REASON_NOT_INDEXED -> notIndexed++;
                    default -> throw new IllegalStateException(
                            "unmapped frame without a pinned reason: " + resolution);
                }
            }
            return new UnmappedSummary(jdk, thirdParty, synthetic, notIndexed,
                    jdk + thirdParty + synthetic + notIndexed);
        }
    }

    /** Rebuild with replaced diagnostics (the 175 facade binding-verdict adapter uses this). */
    public StackTraceExplainResult withDiagnostics(List<Diagnostic> replaced) {
        return new StackTraceExplainResult(status, generationId, graphGenerationId, freshness,
                trace, resolutions, recommendation, unmappedSummary, replaced);
    }
}
