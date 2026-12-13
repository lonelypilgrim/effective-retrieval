package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PageInfo;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 169 — the shared paging/segment-assembly/envelope tail used by BOTH trace read-models. It
 * centralizes the cursor decode (with the stale/invalid diagnostic), the segment-aware paging, per-segment
 * slicing ({@link #pick}), response-confidence aggregation, and {@link TraceResponseEnvelope} construction
 * so neither read-model re-implements that boilerplate (plan follow-up: de-duplicate the read-model tail).
 */
final class TracePager {

    private TracePager() {
    }

    /** The decoded cursor plus any stale/invalid diagnostic it produced (added to the caller's list). */
    static TraceSegmentCursorCodec.DecodeResult decode(String cursor, String generationId,
                                                       String codePrefix, List<Diagnostic> diagnostics) {
        TraceSegmentCursorCodec.DecodeResult decoded = TraceSegmentCursorCodec.decodeFor(cursor, generationId);
        if (decoded.stale()) {
            diagnostics.add(TraceDiagnostics.warn(codePrefix + ".stale_cursor",
                    "Trace cursor was created for a different index generation; restarting.", generationId));
        } else if (decoded.invalid()) {
            diagnostics.add(TraceDiagnostics.warn(codePrefix + ".stale_cursor",
                    "Trace cursor is invalid; restarting.", generationId));
        }
        return decoded;
    }

    /** Page {@code segmentSizes} from the decoded cursor; returns the included per-segment indexes. */
    static TraceSegmentPager.Page page(List<Integer> segmentSizes, int byteEstimate,
                                       TraceSegmentCursorCodec.DecodeResult decoded, int maxResults,
                                       String generationId) {
        return TraceSegmentPager.page(segmentSizes, decoded.segment(), decoded.offset(), maxResults,
                generationId, byteEstimate);
    }

    /** Feature 524: rows before the decoded cursor position across {@code segmentSizes}. */
    static int rowsBefore(List<Integer> segmentSizes, TraceSegmentCursorCodec.DecodeResult decoded) {
        return TraceSegmentPager.precedingItems(segmentSizes, Math.max(0, decoded.segment()),
                Math.max(0, decoded.offset()));
    }

    /** Build the final envelope from a paged page and that page's aggregated hops. */
    static TraceResponseEnvelope envelope(String subject, int maxDepth, int maxResults,
                                          TraceSegmentPager.Page page, List<TraceHop> pagedHops,
                                          GenerationFreshnessState freshnessState,
                                          List<Diagnostic> diagnostics) {
        ContinuationMetadata continuation = page.continuation();
        PageInfo pageInfo = page.pageInfo();
        return new TraceResponseEnvelope(subject, maxDepth, maxResults, continuation, page.truncated(),
                TraceResponseConfidence.from(pagedHops), freshnessState, diagnostics, pageInfo);
    }

    /** Slice {@code items} down to the paged indexes for one segment. */
    static <T> List<T> pick(List<T> items, List<Integer> indexes) {
        List<T> result = new ArrayList<>();
        for (int index : indexes) {
            result.add(items.get(index));
        }
        return result;
    }
}
