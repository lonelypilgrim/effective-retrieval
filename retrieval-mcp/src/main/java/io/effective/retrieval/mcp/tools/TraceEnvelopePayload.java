package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.runtime.trace.TraceResponseConfidence;
import io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope;
import java.util.LinkedHashMap;
import java.util.Map;

/** Feature 169 — appends the shared bounded/resumable envelope fields onto a trace tool payload. */
final class TraceEnvelopePayload {

    private TraceEnvelopePayload() {
    }

    static void append(Map<String, Object> payload, TraceResponseEnvelope envelope) {
        ContinuationMetadata cont = envelope.continuation();
        if (cont != null) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("cursor", cont.cursor());
            c.put("offset", cont.offset());
            c.put("hasMore", cont.hasMore());
            payload.put("continuation", c);
        } else {
            payload.put("continuation", null);
        }
        payload.put("truncated", envelope.truncated());

        PageInfo pageInfo = envelope.pageInfo();
        if (pageInfo != null) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("total", pageInfo.total());
            p.put("returned", pageInfo.returned());
            p.put("hasMore", pageInfo.hasMore());
            p.put("omittedCount", pageInfo.omittedCount());
            p.put("cursor", pageInfo.cursor());
            p.put("byteEstimate", pageInfo.byteEstimate());
            p.put("tokenEstimate", pageInfo.tokenEstimate());
            payload.put("pageInfo", p);
        }
        payload.put("freshnessState", envelope.freshnessState() == null ? null
                : envelope.freshnessState().name());

        TraceResponseConfidence rc = envelope.responseConfidence();
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("highest", rc.highest() == null ? null : rc.highest().name());
        confidence.put("lowest", rc.lowest() == null ? null : rc.lowest().name());
        confidence.put("countsByBand", rc.countsByBand());
        payload.put("responseConfidence", confidence);
    }
}
