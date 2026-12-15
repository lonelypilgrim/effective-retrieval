package io.effective.retrieval.mcp;

import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import java.util.LinkedHashMap;
import java.util.Map;

/** The stamp is never a wire field. An absent stamp on this wrapper requires direct delivery. */
final class StampedPayload extends LinkedHashMap<String, Object> {
    final MaddDeliveryDecision.Stamp stamp;

    StampedPayload(Map<String, Object> body, MaddDeliveryDecision.Stamp stamp) {
        super(body);
        this.stamp = stamp;
    }
}
