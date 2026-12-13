package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.runtime.trace.TraceHop;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 169 — the compact JSON projection of a {@link TraceHop} (RC-002/FR-017). Carries the
 * artifactId/kind/linkType/producer/source/line/reason/confidence and the {@code advisory} presentation
 * flag so an agent can tell EXACT (hard) hops from INFERRED/HEURISTIC (advisory) ones.
 */
public final class TraceHopPayload {

    private TraceHopPayload() {
    }

    public static Map<String, Object> of(TraceHop hop) {
        if (hop == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("artifactId", hop.artifactId());
        payload.put("kind", hop.kind());
        payload.put("linkType", hop.linkType());
        payload.put("producer", hop.producer());
        payload.put("sourcePath", hop.sourcePath());
        payload.put("sourceLine", hop.sourceLine());
        payload.put("sourceLineEnd", hop.sourceLineEnd());
        payload.put("reason", hop.reason());
        payload.put("confidence", hop.confidence() == null ? null : hop.confidence().name());
        payload.put("advisory", hop.advisory());
        return payload;
    }
}
