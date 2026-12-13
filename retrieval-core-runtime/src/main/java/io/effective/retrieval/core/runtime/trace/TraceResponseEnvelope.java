package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PageInfo;
import java.util.List;

/**
 * Feature 169 — the shared bounded/resumable container both capabilities embed (FR-016/RC-006),
 * mirroring the {@code impact}/{@code explain_flow} envelope. It reuses the existing
 * {@link ContinuationMetadata}/{@link PageInfo}/{@link GenerationFreshnessState} types (no
 * reinvention). {@link #responseConfidence} is the aggregate-LOWEST band across emitted hops.
 *
 * <p>Bounding is reported by {@link #truncated} (a section page filled to {@code maxResults} and more
 * results remain in this or a later segment) together with {@link PageInfo#omittedCount()}. There is NO
 * separate {@code budgetExhausted} flag: the per-call walk-budget signal is not separately populatable
 * into this envelope (the forward/reverse section walks are bounded by {@code maxDepth}/{@code maxResults}
 * and folded into {@code truncated}/{@code omittedCount}), so this feature does not expose an
 * always-false flag (see spec FR-016 / Clarification I-1).
 *
 * @param subject            echo of the resolved root (entrypoint match string or canonical db.table id)
 * @param maxDepth           effective depth control
 * @param maxResults         effective per-page result cap
 * @param continuation       segment-aware cursor, or {@code null} when exhausted
 * @param truncated          more results exist in the current or a later segment
 * @param responseConfidence aggregate band (lowest = the weakest band present)
 * @param freshnessState     same source as {@code impact}
 * @param diagnostics        structured, stable-coded; every unhappy path emits one (never an exception)
 * @param pageInfo           the 083 paging vocabulary
 */
public record TraceResponseEnvelope(
        String subject,
        int maxDepth,
        int maxResults,
        ContinuationMetadata continuation,
        boolean truncated,
        TraceResponseConfidence responseConfidence,
        GenerationFreshnessState freshnessState,
        List<Diagnostic> diagnostics,
        PageInfo pageInfo
) {
    public TraceResponseEnvelope {
        subject = subject == null ? "" : subject;
        responseConfidence = responseConfidence == null
                ? new TraceResponseConfidence(null, null, java.util.Map.of())
                : responseConfidence;
        freshnessState = freshnessState == null ? GenerationFreshnessState.NOT_INDEXED : freshnessState;
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }
}
